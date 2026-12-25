package com.music.spotui.data.local

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/** Catalog source separated from playback delivery mode (offline is a subset, not a separate catalog). */
enum class ListeningCatalog(val displayName: String) {
    SPOTIFY("Spotify"),
    YTM("YT Music"),
    LOCAL("Локальные файлы"),
    UNKNOWN_LEGACY("Неизвестно"),
}

/** How the track was delivered during playback. */
enum class PlaybackDelivery {
    ONLINE,
    OFFLINE,
    EXTENSION,
    LOCAL_FILE,
    UNKNOWN,
}

/** Primary screen / entry context where the playback queue was created. */
enum class EntryContext(val label: String) {
    AI_DJ("ИИ DJ"),
    HOME("Главная"),
    EXPLORE("Обзор"),
    LIBRARY("Медиатека"),
    SEARCH("Поиск"),
    ARTIST("Артист"),
    PLAYLIST("Плейлист"),
    UNKNOWN("Неизвестно"),
    ;

    companion object {
        internal fun fromContextUri(contextUri: String): EntryContext? {
            val uri = contextUri.lowercase()
            return when {
                uri.contains(":artist:") || uri.startsWith("ytmusic:artist:") -> ARTIST
                uri.contains(":collection") || uri.contains(":liked") -> LIBRARY
                uri.contains(":playlist:") || uri.contains(":album:") -> PLAYLIST
                uri.contains(":search:") -> SEARCH
                else -> null
            }
        }

        fun resolve(
            isAiDj: Boolean,
            contextUri: String = "",
            contextName: String = "",
            provider: String = "",
            screenHint: EntryContext? = null,
        ): EntryContext {
            if (isAiDj || provider.equals("ai_dj", ignoreCase = true)) return AI_DJ
            fromContextUri(contextUri)?.let { return it }
            if (screenHint != null && screenHint != UNKNOWN) return screenHint
            return if (contextName.isNotBlank() && contextName.contains("DJ", ignoreCase = true)) AI_DJ else UNKNOWN
        }

        fun parse(raw: String?): EntryContext =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) || it.label.equals(raw?.trim(), ignoreCase = true) }
                ?: UNKNOWN
    }
}

/** Provenance of a genre tag: only verified catalog/track/album metadata participates in genre stats. */
enum class GenreSource {
    NONE,
    TRACK_METADATA,
    ALBUM_METADATA,
    CATALOG_VERIFIED,
    LEGACY_UNVERIFIED,
    ;

    val isVerified: Boolean
        get() = this == TRACK_METADATA || this == ALBUM_METADATA || this == CATALOG_VERIFIED

    val priority: Int
        get() = when (this) {
            NONE, LEGACY_UNVERIFIED -> 0
            CATALOG_VERIFIED -> 1
            ALBUM_METADATA -> 2
            TRACK_METADATA -> 3
        }
}

private val INVALID_GENRE_TOKENS = setOf("unknown", "none", "other", "n/a", "null", "без жанра", "<unknown>")

/** Rejects blank and placeholder tags so unverified metadata never blocks real catalog enrichment. */
fun normalizeVerifiedGenre(raw: String?): String? {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return null
    val lower = clean.lowercase(java.util.Locale.ROOT)
    if (lower in INVALID_GENRE_TOKENS) return null
    return clean
}

enum class EventKind {
    MUSIC,
    CLIP,
    EPISODE,
}

internal fun isEpisodeTrackKey(trackKey: String): Boolean {
    if (trackKey.startsWith("spotify:episode:") || trackKey.startsWith("episode:")) return true
    if (trackKey.startsWith("local:")) {
        val raw = trackKey.removePrefix("local:")
        val localId = raw.toLongOrNull()
        if (localId != null && com.music.spotui.data.offline.OfflineStore.byLocalId(localId)?.isEpisode == true) {
            return true
        }
        if (raw.contains("/episode_") || raw.substringAfterLast('/').startsWith("episode_")) {
            return true
        }
    }
    return false
}

enum class ClipVideoType {
    NONE,
    OFFICIAL,
    CANVAS,
    PREVIEW,
    BACKGROUND,
}

/** Position interval [startMs, endMs] inside a track, used for unique 90% completion calculation. */
data class PlayedInterval(val startMs: Long, val endMs: Long)

object PlayedIntervals {
    const val COMPLETION_THRESHOLD = 0.90

    fun merge(intervals: List<PlayedInterval>): List<PlayedInterval> {
        val valid = intervals.filter { it.endMs > it.startMs }.sortedBy { it.startMs }
        if (valid.isEmpty()) return emptyList()
        val out = ArrayList<PlayedInterval>(valid.size)
        var cur = valid[0]
        for (i in 1 until valid.size) {
            val next = valid[i]
            if (next.startMs <= cur.endMs) {
                cur = PlayedInterval(cur.startMs, maxOf(cur.endMs, next.endMs))
            } else {
                out += cur
                cur = next
            }
        }
        out += cur
        return out
    }

    fun uniqueCoveredMs(intervals: List<PlayedInterval>, durationMs: Long): Long {
        if (intervals.isEmpty()) return 0L
        val clamped = if (durationMs > 0L) {
            intervals.mapNotNull { iv ->
                val s = iv.startMs.coerceIn(0L, durationMs)
                val e = iv.endMs.coerceIn(0L, durationMs)
                if (e > s) PlayedInterval(s, e) else null
            }
        } else {
            intervals
        }
        return merge(clamped).sumOf { it.endMs - it.startMs }
    }

    /**
     * Exact 90% unique duration coverage. Returns null when duration or coverage is unmeasured so
     * legacy/unmeasured events are excluded from the "X из Y" denominator.
     */
    fun isCompleted90(intervals: List<PlayedInterval>, durationMs: Long): Boolean? {
        if (durationMs <= 0L || intervals.isEmpty()) return null
        val covered = uniqueCoveredMs(intervals, durationMs)
        return covered.toDouble() / durationMs.toDouble() >= COMPLETION_THRESHOLD
    }
}

/** Per-date/per-hour playback slice for listens crossing hour or midnight boundaries. */
data class TimeSlice(
    val localDate: String,
    val hour: Int,
    val playedMs: Long,
    val visibleOfficialClipMs: Long = 0L,
)

/**
 * Classifies playback routed through LocalPlayer into separated catalog + delivery mode.
 * Fixes the bug where streamed YTM tracks were recorded as LOCAL.
 */
fun classifyLocalPlayback(
    ytmVid: String?,
    spotifyTrackId: String,
    uriScheme: String?,
    isOfflineFile: Boolean,
): Pair<ListeningCatalog, PlaybackDelivery> {
    val cleanYtm = ytmVid?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("spotify:") }
    val cleanSpotify = spotifyTrackId.trim().takeIf { it.isNotEmpty() && !it.startsWith("ytmusic:") }
    return when {
        cleanYtm != null -> ListeningCatalog.YTM to when {
            isOfflineFile || uriScheme == "file" -> PlaybackDelivery.OFFLINE
            uriScheme == "ext-audio" -> PlaybackDelivery.EXTENSION
            else -> PlaybackDelivery.ONLINE
        }
        cleanSpotify != null -> when {
            uriScheme == "ext-audio" -> ListeningCatalog.SPOTIFY to PlaybackDelivery.EXTENSION
            isOfflineFile || uriScheme == "file" -> ListeningCatalog.SPOTIFY to PlaybackDelivery.OFFLINE
            else -> ListeningCatalog.SPOTIFY to PlaybackDelivery.ONLINE
        }
        else -> ListeningCatalog.LOCAL to PlaybackDelivery.LOCAL_FILE
    }
}

/**
 * Profile-scoped listening event persisted in the v2 ledger (`listen_events_v2.jsonl`).
 * Keeps one stable [eventId] across audio <-> clip format toggles so a single launch is never
 * double-counted.
 */
data class ListeningEvent(
    val eventId: String,
    val profileId: String,
    val kind: EventKind = EventKind.MUSIC,
    val trackKey: String,
    val artistId: String = "",
    val title: String,
    val artist: String,
    val artists: List<String> = listOf(artist.substringBefore(",").trim()).filter { it.isNotBlank() },
    val album: String = "",
    val cover: String = "",
    val catalog: ListeningCatalog,
    val delivery: PlaybackDelivery = PlaybackDelivery.ONLINE,
    val offline: Boolean = delivery == PlaybackDelivery.OFFLINE,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val localDate: String,
    val startHour: Int,
    val zoneId: String = ZoneId.systemDefault().id,
    val durationMs: Long = 0L,
    val playedMs: Long,
    val playedIntervals: List<PlayedInterval> = emptyList(),
    val completed90: Boolean? = null,
    val visibleOfficialClipMs: Long = 0L,
    val clipVisible: Boolean = visibleOfficialClipMs > 0L,
    val clipVideoType: ClipVideoType = if (visibleOfficialClipMs > 0L) ClipVideoType.OFFICIAL else ClipVideoType.NONE,
    val entryContext: EntryContext = EntryContext.UNKNOWN,
    val genre: String = "",
    val genreSource: GenreSource = GenreSource.NONE,
    val liked: Boolean = false,
    val likedAtMs: Long? = null,
    val legacy: Boolean = false,
    val slices: List<TimeSlice> = emptyList(),
    val serviceOwnerKey: String? = null,
) {
    val verifiedGenre: String?
        get() {
            if (!genreSource.isVerified) return null
            val clean = genre.trim()
            if (clean.isEmpty() || clean.equals("unknown", ignoreCase = true) || clean == UNTAGGED_GENRE) return null
            return clean
        }

    val isOfficialVisibleClip: Boolean
        get() = clipVideoType == ClipVideoType.OFFICIAL && clipVisible && (visibleOfficialClipMs > 0L || (kind == EventKind.CLIP && playedMs > 0L))

    val effectiveClipMs: Long
        get() = when {
            !isOfficialVisibleClip -> 0L
            visibleOfficialClipMs > 0L -> visibleOfficialClipMs.coerceAtMost(playedMs.coerceAtLeast(0L))
            kind == EventKind.CLIP -> playedMs
            else -> 0L
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("v", 2)
        put("id", eventId)
        put("profile", profileId)
        put("kind", kind.name)
        put("key", trackKey)
        if (artistId.isNotBlank()) put("artistId", artistId)
        put("title", title)
        put("artist", artist)
        put("artists", JSONArray(artists))
        put("album", album)
        if (cover.isNotBlank()) put("cover", cover)
        put("catalog", catalog.name)
        put("delivery", delivery.name)
        put("offline", offline)
        put("startMs", startedAtMs)
        put("endMs", endedAtMs)
        put("day", localDate)
        put("hour", startHour)
        put("tz", zoneId)
        if (durationMs > 0L) put("durMs", durationMs)
        put("playedMs", playedMs)
        if (playedIntervals.isNotEmpty()) {
            val arr = JSONArray()
            playedIntervals.forEach { iv -> arr.put(JSONArray().put(iv.startMs).put(iv.endMs)) }
            put("intervals", arr)
        }
        if (completed90 != null) put("c90", completed90)
        if (visibleOfficialClipMs > 0L) put("clipMs", visibleOfficialClipMs)
        put("clipVis", clipVisible)
        if (clipVideoType != ClipVideoType.NONE) put("clipType", clipVideoType.name)
        put("entry", entryContext.name)
        if (genre.isNotBlank()) put("genre", genre)
        if (genreSource != GenreSource.NONE) put("genreSrc", genreSource.name)
        if (liked) put("liked", true)
        if (likedAtMs != null) put("likedAt", likedAtMs)
        if (legacy) put("legacy", true)
        if (!serviceOwnerKey.isNullOrBlank()) put("serviceOwner", serviceOwnerKey)
        if (slices.isNotEmpty()) {
            val arr = JSONArray()
            slices.forEach { s ->
                arr.put(
                    JSONObject()
                        .put("day", s.localDate)
                        .put("hour", s.hour)
                        .put("ms", s.playedMs)
                        .put("clipMs", s.visibleOfficialClipMs),
                )
            }
            put("slices", arr)
        }
    }

    companion object {
        const val UNTAGGED_GENRE = "Без жанра"

        fun fromJson(o: JSONObject): ListeningEvent? = runCatching {
            val id = o.optString("id").ifBlank { return@runCatching null }
            val title = o.optString("title")
            val artist = o.optString("artist")
            val artistsArr = o.optJSONArray("artists")
            val artists = if (artistsArr != null) {
                List(artistsArr.length()) { artistsArr.optString(it) }.filter { it.isNotBlank() }
            } else {
                listOf(artist.substringBefore(",").trim()).filter { it.isNotBlank() }
            }
            val catalog = runCatching { ListeningCatalog.valueOf(o.optString("catalog", "UNKNOWN_LEGACY")) }
                .getOrDefault(ListeningCatalog.UNKNOWN_LEGACY)
            val delivery = runCatching { PlaybackDelivery.valueOf(o.optString("delivery", "UNKNOWN")) }
                .getOrDefault(PlaybackDelivery.UNKNOWN)
            val kind = runCatching { EventKind.valueOf(o.optString("kind", "MUSIC")) }
                .getOrDefault(EventKind.MUSIC)
            val clipType = runCatching { ClipVideoType.valueOf(o.optString("clipType", "NONE")) }
                .getOrDefault(ClipVideoType.NONE)
            val genreSource = runCatching { GenreSource.valueOf(o.optString("genreSrc", "NONE")) }
                .getOrDefault(GenreSource.NONE)
            val intervals = o.optJSONArray("intervals")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        val pair = arr.optJSONArray(i) ?: continue
                        if (pair.length() >= 2) add(PlayedInterval(pair.optLong(0), pair.optLong(1)))
                    }
                }
            }.orEmpty()
            val slices = o.optJSONArray("slices")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        val so = arr.optJSONObject(i) ?: continue
                        add(
                            TimeSlice(
                                localDate = so.optString("day"),
                                hour = so.optInt("hour", 0).coerceIn(0, 23),
                                playedMs = so.optLong("ms", 0L).coerceAtLeast(0L),
                                visibleOfficialClipMs = so.optLong("clipMs", 0L).coerceAtLeast(0L),
                            ),
                        )
                    }
                }
            }.orEmpty()
            val startMs = o.optLong("startMs", 0L)
            val playedMs = o.optLong("playedMs", 0L).coerceAtLeast(0L)
            val endMs = o.optLong("endMs", startMs + playedMs)
            val tz = o.optString("tz").ifBlank { ZoneId.systemDefault().id }
            val zdt = runCatching { Instant.ofEpochMilli(startMs).atZone(ZoneId.of(tz)) }.getOrNull()
            val day = o.optString("day").ifBlank { zdt?.toLocalDate()?.toString().orEmpty() }
            val hour = if (o.has("hour")) o.optInt("hour").coerceIn(0, 23) else (zdt?.hour ?: 0)
            val clipMs = o.optLong("clipMs", 0L).coerceAtLeast(0L)
            ListeningEvent(
                eventId = id,
                profileId = o.optString("profile", "default"),
                kind = kind,
                trackKey = o.optString("key"),
                artistId = o.optString("artistId"),
                title = title,
                artist = artist,
                artists = artists,
                album = o.optString("album"),
                cover = o.optString("cover"),
                catalog = catalog,
                delivery = delivery,
                offline = o.optBoolean("offline", delivery == PlaybackDelivery.OFFLINE),
                startedAtMs = startMs,
                endedAtMs = endMs,
                localDate = day,
                startHour = hour,
                zoneId = tz,
                durationMs = o.optLong("durMs", 0L).coerceAtLeast(0L),
                playedMs = playedMs,
                playedIntervals = intervals,
                completed90 = if (o.has("c90") && !o.isNull("c90")) o.getBoolean("c90") else null,
                visibleOfficialClipMs = clipMs,
                clipVisible = o.optBoolean("clipVis", clipMs > 0L),
                clipVideoType = clipType,
                entryContext = EntryContext.parse(o.optString("entry")),
                genre = o.optString("genre"),
                genreSource = genreSource,
                liked = o.optBoolean("liked", false),
                likedAtMs = if (o.has("likedAt") && !o.isNull("likedAt")) o.getLong("likedAt") else null,
                legacy = o.optBoolean("legacy", false),
                slices = slices,
                serviceOwnerKey = o.optString("serviceOwner").ifBlank { null },
            )
        }.getOrNull()
    }
}

/**
 * Pure JVM-testable live playback accumulator that turns player ticks, seeks, pauses, buffering,
 * audio <-> clip visibility toggles, repeats, profile switches, and midnight crossings into clean
 * [ListeningEvent]s without double counting.
 */
class ListeningSessionTracker(
    private val minPlayedMs: Long = ListenHistory.MIN_PLAYED_MS,
    private val onRecord: (ListeningEvent) -> Unit,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val ytmOwnerProvider: () -> String? = { ListenHistory.currentYtmAccountKey() },
) {
    private data class ActiveSession(
        val eventId: String,
        val profileId: String,
        val ytmOwnerKey: String?,
        val trackKey: String,
        var artistId: String,
        var title: String,
        var artist: String,
        var artists: List<String>,
        var album: String,
        var cover: String,
        val catalog: ListeningCatalog,
        val delivery: PlaybackDelivery,
        val startedAtMs: Long,
        val zoneId: ZoneId,
        var durationMs: Long,
        var entryContext: EntryContext,
        var genre: String,
        var genreSource: GenreSource,
        var liked: Boolean,
        var likedAtMs: Long?,
        var playedMs: Long = 0L,
        var visibleOfficialClipMs: Long = 0L,
        var lastElapsedMs: Long = 0L,
        var lastWallMs: Long = startedAtMs,
        var lastPositionMs: Long = 0L,
        var wasPlaying: Boolean = false,
        var wasBuffering: Boolean = false,
        var wasVisibleOfficialClip: Boolean = false,
        val intervals: MutableList<PlayedInterval> = ArrayList(),
        val slices: LinkedHashMap<Pair<String, Int>, LongArray> = LinkedHashMap(),
    )

    private val lock = Any()
    private var active: ActiveSession? = null

    @Volatile
    var privateSession: Boolean = false

    fun onTick(
        profileId: String,
        trackKey: String,
        artistId: String = "",
        title: String,
        artist: String,
        artists: List<String>,
        album: String,
        cover: String,
        catalog: ListeningCatalog,
        delivery: PlaybackDelivery,
        durationMs: Long,
        positionMs: Long,
        isPlaying: Boolean,
        isBuffering: Boolean,
        visibleOfficialClip: Boolean,
        clipVideoType: ClipVideoType = if (visibleOfficialClip) ClipVideoType.OFFICIAL else ClipVideoType.NONE,
        entryContext: EntryContext = EntryContext.UNKNOWN,
        genre: String = "",
        genreSource: GenreSource = GenreSource.NONE,
        liked: Boolean = false,
        isEpisode: Boolean = false,
        elapsedNowMs: Long,
        wallNowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ) = synchronized(lock) {
        if (isEpisode || isEpisodeTrackKey(trackKey) || trackKey.isBlank() || title.isBlank()) {
            flushLocked(elapsedNowMs, wallNowMs)
            return@synchronized
        }
        val effectiveVisibleClip = visibleOfficialClip && clipVideoType == ClipVideoType.OFFICIAL
        val effectiveCatalog = when {
            catalog == ListeningCatalog.YTM && trackKey.startsWith("spotify:") -> ListeningCatalog.SPOTIFY
            catalog == ListeningCatalog.SPOTIFY && trackKey.startsWith("ytmusic:") -> ListeningCatalog.YTM
            else -> catalog
        }
        val isYtm = effectiveCatalog == ListeningCatalog.YTM || trackKey.startsWith("ytmusic:")
        val resolvedYtmOwner = if (isYtm) {
            ytmOwnerProvider()?.trim()?.takeIf { it.isNotBlank() } ?: "default"
        } else null

        val cur = active
        if (cur != null) {
            val sameTrack = cur.trackKey == trackKey &&
                cur.profileId == profileId &&
                cur.catalog == effectiveCatalog &&
                cur.ytmOwnerKey == resolvedYtmOwner
            val autoRepeat = sameTrack &&
                cur.durationMs >= minPlayedMs &&
                cur.lastPositionMs >= (cur.durationMs * 0.85).toLong() &&
                positionMs in 0L..3_000L &&
                cur.playedMs >= minPlayedMs

            if (!sameTrack || autoRepeat) {
                accumulateLocked(cur, elapsedNowMs, wallNowMs, positionMs, advancePosition = !autoRepeat && sameTrack)
                flushLocked(elapsedNowMs, wallNowMs)
            } else {
                accumulateLocked(cur, elapsedNowMs, wallNowMs, positionMs, advancePosition = true)
                if (durationMs > 0L) cur.durationMs = durationMs
                if (artistId.isNotBlank() && cur.artistId.isBlank()) cur.artistId = artistId
                if (genreSource.isVerified && (!cur.genreSource.isVerified || genreSource.priority > cur.genreSource.priority)) {
                    cur.genre = genre
                    cur.genreSource = genreSource
                }
                if (liked && !cur.liked) {
                    cur.liked = true
                    cur.likedAtMs = wallNowMs
                } else if (!liked && cur.liked) {
                    cur.liked = false
                    cur.likedAtMs = null
                }
                cur.lastPositionMs = positionMs.coerceAtLeast(0L)
                cur.wasPlaying = isPlaying
                cur.wasBuffering = isBuffering
                cur.wasVisibleOfficialClip = effectiveVisibleClip
                return@synchronized
            }
        }

        if (privateSession) return@synchronized

        active = ActiveSession(
            eventId = idGenerator(),
            profileId = profileId,
            ytmOwnerKey = resolvedYtmOwner,
            trackKey = trackKey,
            artistId = artistId,
            title = title,
            artist = artist,
            artists = artists.ifEmpty { listOf(artist.substringBefore(",").trim()).filter { it.isNotBlank() } },
            album = album,
            cover = cover,
            catalog = effectiveCatalog,
            delivery = delivery,
            startedAtMs = wallNowMs,
            zoneId = zoneId,
            durationMs = durationMs.coerceAtLeast(0L),
            entryContext = entryContext,
            genre = genre,
            genreSource = genreSource,
            liked = liked,
            likedAtMs = if (liked) wallNowMs else null,
            lastElapsedMs = elapsedNowMs,
            lastWallMs = wallNowMs,
            lastPositionMs = positionMs.coerceAtLeast(0L),
            wasPlaying = isPlaying,
            wasBuffering = isBuffering,
            wasVisibleOfficialClip = effectiveVisibleClip,
        )
    }

    /** Called when playback seeks so the jump does not create a fake continuous covered interval. */
    fun onSeek(toPositionMs: Long, elapsedNowMs: Long, wallNowMs: Long) = synchronized(lock) {
        val cur = active ?: return@synchronized
        accumulateLocked(cur, elapsedNowMs, wallNowMs, cur.lastPositionMs, advancePosition = false)
        cur.lastPositionMs = toPositionMs.coerceAtLeast(0L)
    }

    fun onClipVisibilityChanged(trackKey: String, visible: Boolean, elapsedNowMs: Long, wallNowMs: Long) =
        synchronized(lock) {
            if (active?.trackKey != trackKey) return@synchronized
            onClipVisibilityChanged(visible, elapsedNowMs = elapsedNowMs, wallNowMs = wallNowMs)
        }
    /** Called when visible official clip state toggles (audio <-> clip / fullscreen / background). */
    fun onClipVisibilityChanged(
        visibleOfficialClip: Boolean,
        clipVideoType: ClipVideoType = if (visibleOfficialClip) ClipVideoType.OFFICIAL else ClipVideoType.NONE,
        elapsedNowMs: Long,
        wallNowMs: Long,
    ) = synchronized(lock) {
        val cur = active ?: return@synchronized
        accumulateLocked(cur, elapsedNowMs, wallNowMs, cur.lastPositionMs, advancePosition = false)
        cur.wasVisibleOfficialClip = visibleOfficialClip && clipVideoType == ClipVideoType.OFFICIAL
    }

    fun onLikedChanged(trackKey: String, liked: Boolean, wallNowMs: Long) = synchronized(lock) {
        val cur = active ?: return@synchronized
        if (cur.trackKey != trackKey) return@synchronized
        cur.liked = liked
        cur.likedAtMs = if (liked) wallNowMs else null
    }

    fun flush(elapsedNowMs: Long, wallNowMs: Long) = synchronized(lock) {
        val cur = active ?: return@synchronized
        accumulateLocked(cur, elapsedNowMs, wallNowMs, cur.lastPositionMs, advancePosition = false)
        flushLocked(elapsedNowMs, wallNowMs)
    }

    private fun accumulateLocked(
        cur: ActiveSession,
        elapsedNowMs: Long,
        wallNowMs: Long,
        newPositionMs: Long,
        advancePosition: Boolean,
    ) {
        val deltaElapsed = (elapsedNowMs - cur.lastElapsedMs).coerceAtLeast(0L)
        if (!privateSession && cur.wasPlaying && !cur.wasBuffering && deltaElapsed > 0L) {
            cur.playedMs += deltaElapsed
            val clipDelta = if (cur.wasVisibleOfficialClip) deltaElapsed else 0L
            cur.visibleOfficialClipMs += clipDelta
            addWallSlices(cur, cur.lastWallMs, deltaElapsed, cur.wasVisibleOfficialClip)

            if (advancePosition) {
                val deltaPos = newPositionMs - cur.lastPositionMs
                // Only record continuous forward playback (reject manual forward seeks).
                val maxPlausiblePosDelta = (deltaElapsed * 2L) + 2_500L
                if (deltaPos > 0L && deltaPos <= maxPlausiblePosDelta) {
                    cur.intervals += PlayedInterval(cur.lastPositionMs, newPositionMs)
                }
            } else {
                val cap = cur.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
                val end = minOf(cur.lastPositionMs + deltaElapsed, cap)
                if (end > cur.lastPositionMs) {
                    cur.intervals += PlayedInterval(cur.lastPositionMs, end)
                    cur.lastPositionMs = end
                }
            }
        }
        cur.lastElapsedMs = elapsedNowMs
        cur.lastWallMs = wallNowMs
    }

    private fun addWallSlices(cur: ActiveSession, segmentStartWallMs: Long, durationMs: Long, visibleClip: Boolean) {
        if (durationMs <= 0L) return
        var cursor = segmentStartWallMs
        val end = segmentStartWallMs + durationMs
        while (cursor < end) {
            val zdt: ZonedDateTime = Instant.ofEpochMilli(cursor).atZone(cur.zoneId)
            val nextHourStart = zdt.truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
            val chunkEnd = minOf(end, nextHourStart)
            val chunkMs = (chunkEnd - cursor).coerceAtLeast(0L)
            if (chunkMs > 0L) {
                val key = zdt.toLocalDate().toString() to zdt.hour
                val acc = cur.slices.getOrPut(key) { longArrayOf(0L, 0L) }
                acc[0] += chunkMs
                if (visibleClip) acc[1] += chunkMs
            }
            cursor = if (chunkEnd > cursor) chunkEnd else end
        }
    }

    private fun flushLocked(elapsedNowMs: Long, wallNowMs: Long) {
        val cur = active ?: return
        active = null
        if (privateSession || cur.playedMs < minPlayedMs || cur.title.isBlank()) return

        val merged = PlayedIntervals.merge(cur.intervals)
        val completed = PlayedIntervals.isCompleted90(merged, cur.durationMs)
        val startZdt = Instant.ofEpochMilli(cur.startedAtMs).atZone(cur.zoneId)
        val sliceList = cur.slices.entries.map { (k, v) ->
            TimeSlice(localDate = k.first, hour = k.second, playedMs = v[0], visibleOfficialClipMs = v[1])
        }
        val event = ListeningEvent(
            eventId = cur.eventId,
            profileId = cur.profileId,
            kind = EventKind.MUSIC,
            trackKey = cur.trackKey,
            artistId = cur.artistId,
            title = cur.title,
            artist = cur.artist,
            artists = cur.artists,
            album = cur.album,
            cover = cur.cover,
            catalog = cur.catalog,
            delivery = cur.delivery,
            offline = cur.delivery == PlaybackDelivery.OFFLINE,
            startedAtMs = cur.startedAtMs,
            endedAtMs = wallNowMs.coerceAtLeast(cur.startedAtMs + cur.playedMs),
            localDate = startZdt.toLocalDate().toString(),
            startHour = startZdt.hour,
            zoneId = cur.zoneId.id,
            durationMs = cur.durationMs,
            playedMs = cur.playedMs,
            playedIntervals = merged,
            completed90 = completed,
            visibleOfficialClipMs = cur.visibleOfficialClipMs,
            clipVisible = cur.visibleOfficialClipMs > 0L,
            clipVideoType = if (cur.visibleOfficialClipMs > 0L) ClipVideoType.OFFICIAL else ClipVideoType.NONE,
            entryContext = cur.entryContext,
            genre = cur.genre,
            genreSource = cur.genreSource,
            liked = cur.liked,
            likedAtMs = cur.likedAtMs,
            legacy = false,
            slices = sliceList,
            serviceOwnerKey = if (cur.catalog == ListeningCatalog.YTM || cur.trackKey.startsWith("ytmusic:")) {
                cur.ytmOwnerKey
            } else {
                cur.profileId
            },
        )
        onRecord(event)
    }
}
