package com.music.spotui.ai

import android.content.Context
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.TrackMatcher
import com.music.spotui.data.writeTextSafely
import com.music.spotui.di.Graph
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ln
import kotlin.math.max

/**
 * Coarse listening time-of-day bucket used by [TasteMemory] and Stage 1 [DirectorPrompt].
 */
enum class TimeBucket(val ruLabel: String, val fallbackQuery: String) {
    MORNING("Утро", "Morning Indie Chill Feel Good"),
    DAY("День", "Daytime Focus Electronic Pop"),
    EVENING("Вечер", "Evening Synth Indie Vibes"),
    NIGHT("Ночь", "Night Drive Ambient Chill"),
    ;

    fun dailyIdeaSlot(): Int = when (this) {
        MORNING -> 0
        DAY -> 1
        EVENING, NIGHT -> 2
    }

    companion object {
        fun fromHour(hourOfDay: Int): TimeBucket = when (hourOfDay) {
            in 5..11 -> MORNING
            in 12..17 -> DAY
            in 18..22 -> EVENING
            else -> NIGHT
        }

        fun current(
            nowMs: Long = System.currentTimeMillis(),
            zone: TimeZone = TimeZone.getDefault(),
        ): TimeBucket {
            val cal = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
            return fromHour(cal.get(Calendar.HOUR_OF_DAY))
        }

        fun localDateKey(
            nowMs: Long = System.currentTimeMillis(),
            zone: TimeZone = TimeZone.getDefault(),
        ): String {
            val cal = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
            val y = cal.get(Calendar.YEAR)
            val m = cal.get(Calendar.MONTH) + 1
            val d = cal.get(Calendar.DAY_OF_MONTH)
            return "%04d-%02d-%02d".format(Locale.ROOT, y, m, d)
        }
    }
}

/**
 * Lightweight library track descriptor ingested from Spotify / YouTube Music long-term libraries.
 */
data class TasteSeedTrack(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val service: ServiceSource = ServiceSource.SPOTIFY,
    val genreHints: List<String> = emptyList(),
    val coverUri: String = "",
)

/**
 * Playlist context from Spotify or YouTube Music used to co-cluster artists into [TasteIsland]s.
 */
data class PlaylistTasteContext(
    val id: String,
    val title: String,
    val service: ServiceSource,
    val tracks: List<TasteSeedTrack>,
)

/**
 * Long-term library snapshot across Spotify and YouTube Music.
 */
data class LibraryTasteSnapshot(
    val spotifyLikedTracks: List<TasteSeedTrack> = emptyList(),
    val ytmLikedTracks: List<TasteSeedTrack> = emptyList(),
    val topArtists: List<String> = emptyList(),
    val recentTracks: List<TasteSeedTrack> = emptyList(),
    val playlistContexts: List<PlaylistTasteContext> = emptyList(),
)

/**
 * A distinct thematic cluster of the listener's taste (`4–6` islands when enough data exists).
 * Rotating between islands lets `OPEN_FLOW` and `↻ Новая волна` shift musical direction cleanly.
 */
data class TasteIsland(
    val id: String,
    val label: String,
    val topArtists: List<String>,
    val seedTracks: List<AnchorPick>,
    val keywords: List<String>,
    val weight: Double,
    val preferredTimeBucket: TimeBucket? = null,
)

/**
 * Compact summary passed to Stage 1 [DirectorPrompt] and Stage 2 [CandidateRetriever].
 */
data class TastePromptContext(
    val topArtists: List<String> = emptyList(),
    val activeIsland: TasteIsland? = null,
    val allIslands: List<TasteIsland> = emptyList(),
    val recentAvoidList: List<String> = emptyList(),
    val libraryTrackCount: Int = 0,
)

@Serializable
data class PlayedEntry(
    val trackKey: String,
    val canonicalKey: String,
    val artist: String,
    val title: String,
    val playedAtMs: Long,
)

/**
 * 7-day rolling anti-repeat history indexed by both exact track ID/URI and canonical `(artist, title)`
 * so the same song never repeats across Spotify and YouTube Music within 7 days.
 */
class AntiRepeatHistory(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = ArrayList<PlayedEntry>()

    @Synchronized
    fun record(trackId: String, artist: String, title: String, playedAtMs: Long = clock()) {
        val cleanId = trackId.trim()
        val canonical = canonicalTrackKey(artist, title)
        if (cleanId.isEmpty() && canonical.isEmpty()) return
        pruneLocked(playedAtMs)
        entries.removeAll { existing ->
            (cleanId.isNotEmpty() && existing.trackKey == cleanId) ||
                (canonical.isNotEmpty() && existing.canonicalKey == canonical)
        }
        entries += PlayedEntry(
            trackKey = cleanId,
            canonicalKey = canonical,
            artist = artist.trim(),
            title = title.trim(),
            playedAtMs = playedAtMs,
        )
    }

    @Synchronized
    fun isWithinCooldown(
        trackId: String,
        artist: String,
        title: String,
        nowMs: Long = clock(),
    ): Boolean {
        pruneLocked(nowMs)
        val cleanId = trackId.trim()
        val canonical = canonicalTrackKey(artist, title)
        val cutoff = nowMs - WINDOW_MS
        return entries.any { entry ->
            entry.playedAtMs >= cutoff && entry.playedAtMs <= nowMs && (
                (cleanId.isNotEmpty() && entry.trackKey == cleanId) ||
                    (canonical.isNotEmpty() && entry.canonicalKey == canonical)
                )
        }
    }

    @Synchronized
    fun recentEntries(nowMs: Long = clock()): List<PlayedEntry> {
        pruneLocked(nowMs)
        return entries.sortedByDescending { it.playedAtMs }
    }

    @Synchronized
    fun prune(nowMs: Long = clock()) {
        pruneLocked(nowMs)
    }

    @Synchronized
    internal fun snapshot(): List<PlayedEntry> = entries.toList()

    @Synchronized
    internal fun restore(list: List<PlayedEntry>, nowMs: Long = clock()) {
        entries.clear()
        entries.addAll(list)
        pruneLocked(nowMs)
    }

    private fun pruneLocked(nowMs: Long) {
        val cutoff = nowMs - WINDOW_MS
        entries.removeAll { it.playedAtMs < cutoff }
    }

    companion object {
        const val WINDOW_MS: Long = 7L * 24L * 60L * 60L * 1000L

        fun canonicalTrackKey(artist: String, title: String): String {
            val normTitle = TrackMatcher.normalizeTitle(title)
            val normArtist = TrackMatcher.normalizeArtists(artist).firstOrNull().orEmpty()
            return if (normTitle.isBlank() && normArtist.isBlank()) ""
            else "$normArtist|$normTitle"
        }
    }
}

@Serializable
private data class ArtistAffinityRecord(
    val displayName: String,
    var passiveScore: Double = 0.0,
    var libraryScore: Double = 0.0,
    var completedCount: Int = 0,
    var replayCount: Int = 0,
    var earlySkipCount: Int = 0,
    var lastInteractionMs: Long = 0L,
    val timeBucketScores: MutableMap<String, Double> = LinkedHashMap(),
    val tagScores: MutableMap<String, Double> = LinkedHashMap(),
    val sampleTracks: MutableList<String> = ArrayList(),
)

@Serializable
private data class TrackAffinityRecord(
    val trackKey: String,
    val canonicalKey: String,
    val artist: String,
    val title: String,
    var passiveScore: Double = 0.0,
    var libraryScore: Double = 0.0,
    var suppressUntilMs: Long = 0L,
    var lastPlayedMs: Long = 0L,
    val tags: MutableList<String> = ArrayList(),
)

@Serializable
private data class TasteMemoryState(
    val artists: MutableMap<String, ArtistAffinityRecord> = LinkedHashMap(),
    val tracks: MutableMap<String, TrackAffinityRecord> = LinkedHashMap(),
    val antiRepeat: MutableList<PlayedEntry> = ArrayList(),
    val syncedLibraryKeys: MutableSet<String> = LinkedHashSet(),
    var lastLibrarySyncMs: Long = 0L,
    val dismissedTopics: MutableSet<String> = LinkedHashSet(),
    val recommendationDays: MutableMap<String, MutableSet<String>> = LinkedHashMap(),
)

/**
 * Passive global taste memory for Orpheus AI DJ 2.0.
 * Respects private sessions, per-profile isolation, dismissed idea topics (without blocking artists),
 * and unique-day recommendation exposure counters.
 */
class TasteMemory(
    private val storageFile: File? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeZone: TimeZone = TimeZone.getDefault(),
    private val isPrivateSession: () -> Boolean = { false },
) {
    private val lock = Any()
    private var state = TasteMemoryState()
    val antiRepeat = AntiRepeatHistory(clock)

    init {
        loadFromDisk()
    }

    /**
     * Records a passive or explicit playback observation. Ignored during private sessions.
     */
    fun recordPlayback(
        trackId: String,
        artist: String,
        title: String,
        playedMs: Long,
        durationMs: Long,
        genreHints: List<String> = emptyList(),
        replayCount: Int = 0,
        explicitlySkipped: Boolean = false,
        atMs: Long = clock(),
    ) {
        if (isPrivateSession()) return
        val cleanArtist = artist.trim()
        val cleanTitle = title.trim()
        if (cleanArtist.isEmpty() && cleanTitle.isEmpty()) return

        val canonical = AntiRepeatHistory.canonicalTrackKey(cleanArtist, cleanTitle)
        val recordKey = canonical.ifEmpty { trackId.trim() }
        val completionRatio = if (durationMs > 0L) playedMs.toDouble() / durationMs.toDouble() else 0.0
        val completed = completionRatio >= COMPLETION_RATIO_THRESHOLD ||
            (durationMs <= 0L && playedMs >= UNBOUNDED_COMPLETION_MS)
        val earlySkip = !completed && (
            (explicitlySkipped && playedMs < EARLY_SKIP_MS) ||
                (!explicitlySkipped && durationMs >= MIN_TRACK_FOR_IMPLICIT_SKIP_MS &&
                    playedMs in 1L until EARLY_SKIP_MS && replayCount == 0)
            )
        val bucket = TimeBucket.current(atMs, timeZone)
        val artists = extractArtists(cleanArtist)
        val tags = (genreHints + inferTagsFromText("$cleanArtist $cleanTitle"))
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()

        synchronized(lock) {
            val trackRec = state.tracks.getOrPut(recordKey) {
                TrackAffinityRecord(
                    trackKey = trackId.trim(),
                    canonicalKey = canonical,
                    artist = cleanArtist,
                    title = cleanTitle,
                )
            }
            trackRec.lastPlayedMs = max(trackRec.lastPlayedMs, atMs)
            tags.forEach { t -> if (t !in trackRec.tags && trackRec.tags.size < 12) trackRec.tags += t }

            if (completed) {
                trackRec.passiveScore += PASSIVE_COMPLETION_TRACK_BOOST
                trackRec.suppressUntilMs = 0L
            } else if (completionRatio >= MID_LISTEN_RATIO) {
                trackRec.passiveScore += PASSIVE_MID_LISTEN_BOOST
            }

            if (replayCount > 0) {
                trackRec.passiveScore += PASSIVE_REPLAY_BOOST * replayCount
                trackRec.suppressUntilMs = 0L
            }

            if (earlySkip) {
                trackRec.passiveScore = max(-6.0, trackRec.passiveScore - EARLY_SKIP_TRACK_PENALTY)
                trackRec.suppressUntilMs = max(trackRec.suppressUntilMs, atMs + SUPPRESSION_WINDOW_MS)
            }

            for (a in artists) {
                val aKey = normalizeArtistKey(a)
                if (aKey.isEmpty()) continue
                val aRec = state.artists.getOrPut(aKey) {
                    ArtistAffinityRecord(displayName = a)
                }
                aRec.lastInteractionMs = max(aRec.lastInteractionMs, atMs)
                if (completed) {
                    aRec.passiveScore += PASSIVE_COMPLETION_ARTIST_BOOST
                    aRec.completedCount += 1
                    val prevBucket = aRec.timeBucketScores[bucket.name] ?: 0.0
                    aRec.timeBucketScores[bucket.name] = prevBucket + 1.5
                    for (tag in tags) {
                        aRec.tagScores[tag] = (aRec.tagScores[tag] ?: 0.0) + 1.5
                    }
                    addSampleTrack(aRec, cleanArtist, cleanTitle)
                } else if (completionRatio >= MID_LISTEN_RATIO) {
                    aRec.passiveScore += 0.6
                    val prevBucket = aRec.timeBucketScores[bucket.name] ?: 0.0
                    aRec.timeBucketScores[bucket.name] = prevBucket + 0.4
                    addSampleTrack(aRec, cleanArtist, cleanTitle)
                }

                if (replayCount > 0) {
                    aRec.passiveScore += PASSIVE_REPLAY_ARTIST_BOOST * replayCount
                    aRec.replayCount += replayCount
                    addSampleTrack(aRec, cleanArtist, cleanTitle)
                }

                if (earlySkip) {
                    aRec.passiveScore = max(-4.0, aRec.passiveScore - EARLY_SKIP_ARTIST_PENALTY)
                    aRec.earlySkipCount += 1
                }
            }

            if (playedMs >= ANTI_REPEAT_MIN_PLAYED_MS || earlySkip) {
                antiRepeat.record(trackId, cleanArtist, cleanTitle, atMs)
            }
            saveLocked()
        }
    }

    /**
     * Records an explicit like/unlike if the user chooses to tap `♥`. Ignored during private sessions.
     */
    fun recordExplicitLike(
        trackId: String,
        artist: String,
        title: String,
        liked: Boolean,
        genreHints: List<String> = emptyList(),
        atMs: Long = clock(),
    ) {
        if (isPrivateSession()) return
        val canonical = AntiRepeatHistory.canonicalTrackKey(artist, title)
        val recordKey = canonical.ifEmpty { trackId.trim() }
        if (recordKey.isEmpty()) return
        synchronized(lock) {
            val trackRec = state.tracks.getOrPut(recordKey) {
                TrackAffinityRecord(trackId.trim(), canonical, artist.trim(), title.trim())
            }
            trackRec.passiveScore += if (liked) 3.5 else -2.5
            if (liked) trackRec.suppressUntilMs = 0L

            for (a in extractArtists(artist)) {
                val aKey = normalizeArtistKey(a)
                if (aKey.isEmpty()) continue
                val aRec = state.artists.getOrPut(aKey) { ArtistAffinityRecord(displayName = a) }
                aRec.passiveScore += if (liked) 2.5 else -1.0
                aRec.lastInteractionMs = max(aRec.lastInteractionMs, atMs)
                genreHints.forEach { t ->
                    val cleanTag = t.trim().lowercase(Locale.ROOT)
                    if (cleanTag.isNotEmpty()) {
                        aRec.tagScores[cleanTag] = (aRec.tagScores[cleanTag] ?: 0.0) + (if (liked) 1.5 else -0.5)
                    }
                }
                if (liked) addSampleTrack(aRec, artist.trim(), title.trim())
            }
            saveLocked()
        }
    }

    /**
     * Tracks unique local dates a recommendation release was surfaced without counting page reloads.
     */
    fun recordRecommendationExposure(releaseId: String, localDateKey: String = TimeBucket.localDateKey(clock(), timeZone)) {
        if (isPrivateSession() || releaseId.isBlank() || localDateKey.isBlank()) return
        synchronized(lock) {
            val days = state.recommendationDays.getOrPut(releaseId.trim()) { LinkedHashSet() }
            if (days.add(localDateKey)) {
                if (state.recommendationDays.size > 200) {
                    val firstKey = state.recommendationDays.keys.firstOrNull()
                    if (firstKey != null) state.recommendationDays.remove(firstKey)
                }
                saveLocked()
            }
        }
    }

    fun recommendationUniqueDays(releaseId: String): Int = synchronized(lock) {
        state.recommendationDays[releaseId.trim()]?.size ?: 0
    }

    /**
     * Dismisses a DJ idea topic without blocking any artist in taste memory (`DJ.md` §1).
     */
    fun dismissIdeaTopic(topicId: String) {
        val clean = topicId.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return
        synchronized(lock) {
            if (state.dismissedTopics.add(clean)) {
                saveLocked()
            }
        }
    }

    fun isTopicDismissed(topicId: String): Boolean = synchronized(lock) {
        topicId.trim().lowercase(Locale.ROOT) in state.dismissedTopics
    }

    fun clearDismissedTopics() = synchronized(lock) {
        if (state.dismissedTopics.isNotEmpty()) {
            state.dismissedTopics.clear()
            saveLocked()
        }
    }

    /**
     * Marks emitted wave tracks in the 7-day [AntiRepeatHistory] so consecutive waves never repeat.
     */
    fun recordWaveEmitted(tracks: List<DualTrackItem>, atMs: Long = clock()) {
        if (isPrivateSession() || tracks.isEmpty()) return
        synchronized(lock) {
            for (t in tracks) {
                antiRepeat.record(t.id.ifBlank { t.uri }, t.artist, t.title, atMs)
            }
            saveLocked()
        }
    }

    /**
     * Ingests all-time Spotify + YouTube Music library tracks, top artists, recents, and playlists.
     * Idempotent across repeated calls for the same library items.
     */
    fun syncLibrarySnapshot(snapshot: LibraryTasteSnapshot, atMs: Long = clock()) {
        if (isPrivateSession()) return
        synchronized(lock) {
            fun ingestTrack(t: TasteSeedTrack, baseScore: Double, extraTags: List<String> = emptyList()) {
                val canonical = AntiRepeatHistory.canonicalTrackKey(t.artist, t.title)
                val key = canonical.ifEmpty { t.id.ifBlank { t.uri } }
                if (key.isEmpty()) return
                val tags = (t.genreHints + extraTags + inferTagsFromText("${t.artist} ${t.title} ${t.album}"))
                    .map { it.trim().lowercase(Locale.ROOT) }
                    .filter { it.isNotEmpty() }
                    .distinct()

                val trackRec = state.tracks.getOrPut(key) {
                    TrackAffinityRecord(t.id.ifBlank { t.uri }, canonical, t.artist.trim(), t.title.trim())
                }
                trackRec.libraryScore = max(trackRec.libraryScore, baseScore)
                tags.forEach { tag -> if (tag !in trackRec.tags && trackRec.tags.size < 12) trackRec.tags += tag }

                val syncToken = "trk:${t.service.name}:$key"
                val isNew = state.syncedLibraryKeys.add(syncToken)
                for (a in extractArtists(t.artist)) {
                    val aKey = normalizeArtistKey(a)
                    if (aKey.isEmpty()) continue
                    val aRec = state.artists.getOrPut(aKey) { ArtistAffinityRecord(displayName = a) }
                    if (isNew) {
                        aRec.libraryScore += baseScore * 0.7
                        for (tag in tags) {
                            aRec.tagScores[tag] = (aRec.tagScores[tag] ?: 0.0) + 1.0
                        }
                    } else if (aRec.libraryScore < baseScore * 0.7) {
                        aRec.libraryScore = baseScore * 0.7
                    }
                    addSampleTrack(aRec, t.artist.trim(), t.title.trim())
                }
            }

            snapshot.spotifyLikedTracks.forEach { ingestTrack(it, 2.0) }
            snapshot.ytmLikedTracks.forEach { ingestTrack(it, 2.0) }
            snapshot.recentTracks.forEach { ingestTrack(it, 1.4) }
            snapshot.playlistContexts.forEach { pl ->
                val plTags = inferTagsFromText(pl.title) + listOf("playlist:${pl.title.trim().lowercase(Locale.ROOT)}")
                pl.tracks.forEach { ingestTrack(it, 1.5, plTags) }
            }
            snapshot.topArtists.forEachIndexed { idx, artistName ->
                val clean = artistName.trim()
                val aKey = normalizeArtistKey(clean)
                if (aKey.isNotEmpty()) {
                    val aRec = state.artists.getOrPut(aKey) { ArtistAffinityRecord(displayName = clean) }
                    val rankBoost = max(1.0, 3.0 - idx * 0.1)
                    aRec.libraryScore = max(aRec.libraryScore, rankBoost)
                    inferTagsFromText(clean).forEach { tag ->
                        aRec.tagScores[tag] = max(aRec.tagScores[tag] ?: 0.0, 1.0)
                    }
                }
            }
            state.lastLibrarySyncMs = atMs
            saveLocked()
        }
    }

    fun isRecentlyPlayed(
        trackId: String,
        artist: String,
        title: String,
        nowMs: Long = clock(),
    ): Boolean = antiRepeat.isWithinCooldown(trackId, artist, title, nowMs)

    fun isSuppressed(
        trackId: String,
        artist: String,
        title: String,
        nowMs: Long = clock(),
    ): Boolean = synchronized(lock) {
        val canonical = AntiRepeatHistory.canonicalTrackKey(artist, title)
        val rec = state.tracks[canonical] ?: state.tracks[trackId.trim()] ?: return@synchronized false
        rec.suppressUntilMs > nowMs
    }

    /**
     * Normalized affinity in `0.0..1.0` (can be negative if strongly skipped, clamped to `-0.5..1.0`).
     */
    fun artistAffinity(
        artist: String,
        timeBucket: TimeBucket? = null,
        nowMs: Long = clock(),
    ): Double = synchronized(lock) {
        val names = extractArtists(artist)
        if (names.isEmpty()) return@synchronized 0.0
        var best = 0.0
        for (name in names) {
            val rec = state.artists[normalizeArtistKey(name)] ?: continue
            val raw = effectiveArtistScore(rec, timeBucket, nowMs)
            val norm = if (raw >= 0.0) {
                (1.0 - kotlin.math.exp(-raw / 5.0)).coerceIn(0.0, 1.0)
            } else {
                (raw / 6.0).coerceIn(-0.5, 0.0)
            }
            if (norm > best || best == 0.0) best = norm
        }
        best
    }

    fun trackAffinity(
        trackId: String,
        artist: String,
        title: String,
        nowMs: Long = clock(),
    ): Double = synchronized(lock) {
        val canonical = AntiRepeatHistory.canonicalTrackKey(artist, title)
        val rec = state.tracks[canonical] ?: state.tracks[trackId.trim()]
        val trackScore = if (rec != null) {
            val suppressedPenalty = if (rec.suppressUntilMs > nowMs) -3.0 else 0.0
            rec.passiveScore + rec.libraryScore + suppressedPenalty
        } else 0.0
        val artScore = artistAffinity(artist, TimeBucket.current(nowMs, timeZone), nowMs)
        ((trackScore / 6.0) + artScore * 0.5).coerceIn(-1.0, 1.0)
    }

    fun tagAffinity(tags: List<String>): Double = synchronized(lock) {
        if (tags.isEmpty()) return@synchronized 0.0
        var sum = 0.0
        for (tag in tags) {
            val clean = tag.trim().lowercase(Locale.ROOT)
            if (clean.isEmpty()) continue
            val maxArtistTag = state.artists.values.maxOfOrNull { it.tagScores[clean] ?: 0.0 } ?: 0.0
            sum += maxArtistTag
        }
        (1.0 - kotlin.math.exp(-sum / 6.0)).coerceIn(0.0, 1.0)
    }

    /**
     * Groups the user's listening history and library into `4–6` distinct thematic [TasteIsland]s.
     */
    fun computeIslands(nowMs: Long = clock()): List<TasteIsland> = synchronized(lock) {
        val rankedArtists = state.artists.entries
            .map { (key, rec) -> Triple(key, rec, effectiveArtistScore(rec, null, nowMs)) }
            .filter { it.third > 0.1 }
            .sortedByDescending { it.third }

        if (rankedArtists.isEmpty()) return@synchronized emptyList()

        val bucketMap = LinkedHashMap<String, MutableList<Triple<String, ArtistAffinityRecord, Double>>>()
        val unassigned = ArrayList<Triple<String, ArtistAffinityRecord, Double>>()

        for (entry in rankedArtists) {
            val rec = entry.second
            val matchedTheme = findDominantTheme(rec)
            if (matchedTheme != null) {
                bucketMap.getOrPut(matchedTheme.id) { ArrayList() }.add(entry)
            } else {
                unassigned += entry
            }
        }

        for (entry in unassigned) {
            val rec = entry.second
            val plTag = rec.tagScores.entries
                .filter { it.key.startsWith("playlist:") }
                .maxByOrNull { it.value }
                ?.key
            val tb = dominantTimeBucket(rec)
            val key = plTag ?: tb?.let { "time_${it.name.lowercase(Locale.ROOT)}" } ?: "core_taste"
            bucketMap.getOrPut(key) { ArrayList() }.add(entry)
        }

        val targetMin = minOf(4, rankedArtists.size)
        while (bucketMap.size < targetMin) {
            val largestKey = bucketMap.entries
                .filter { it.value.size > 1 }
                .maxByOrNull { it.value.size }
                ?.key ?: break
            val list = bucketMap.getValue(largestKey)
            val splitIdx = (list.size + 1) / 2
            val moved = list.subList(splitIdx, list.size).toList()
            list.subList(splitIdx, list.size).clear()
            val newKey = "cluster_${bucketMap.size + 1}_${moved.first().first}"
            bucketMap[newKey] = moved.toMutableList()
        }

        while (bucketMap.size > 6) {
            val smallest = bucketMap.entries.minByOrNull { e -> e.value.sumOf { it.third } } ?: break
            bucketMap.remove(smallest.key)
            val target = bucketMap.entries.minByOrNull { it.value.size } ?: break
            target.value.addAll(smallest.value)
        }

        bucketMap.entries.map { (bucketId, members) ->
            val sortedMembers = members.sortedByDescending { it.third }
            val themeDef = THEME_DEFS.firstOrNull { it.id == bucketId }
            val topArtists = sortedMembers.map { it.second.displayName }.distinct().take(6)
            val seedTracks = sortedMembers.flatMap { (_, rec, _) ->
                rec.sampleTracks.mapNotNull { raw ->
                    val parts = raw.split('\u0000')
                    if (parts.size == 2) AnchorPick(parts[0], parts[1]) else null
                }
            }.distinctBy { "${it.artist.lowercase(Locale.ROOT)}|${it.title.lowercase(Locale.ROOT)}" }.take(6)

            val keywords = (themeDef?.keywords ?: emptyList()) +
                sortedMembers.flatMap { it.second.tagScores.keys }
                    .map { it.removePrefix("playlist:") }
                    .distinct()
                    .take(6)

            val label = when {
                themeDef != null -> themeDef.label
                bucketId.startsWith("playlist:") -> bucketId.removePrefix("playlist:")
                    .replaceFirstChar { it.titlecase(Locale.ROOT) }
                bucketId.startsWith("time_") -> {
                    val tb = TimeBucket.entries.firstOrNull {
                        it.name.equals(bucketId.removePrefix("time_"), ignoreCase = true)
                    }
                    when (tb) {
                        TimeBucket.MORNING -> "Утренний поток"
                        TimeBucket.DAY -> "Дневной микс"
                        TimeBucket.EVENING -> "Вечерняя волна"
                        TimeBucket.NIGHT -> "Ночная сессия"
                        null -> "Личная волна"
                    }
                }
                else -> topArtists.take(2).joinToString(" & ").ifBlank { "Персональный остров" }
            }

            val totalWeight = sortedMembers.sumOf { it.third }
            val prefBucket = sortedMembers
                .flatMap { it.second.timeBucketScores.entries }
                .groupBy({ it.key }, { it.value })
                .mapValues { (_, vals) -> vals.sum() }
                .maxByOrNull { it.value }
                ?.key
                ?.let { name -> TimeBucket.entries.firstOrNull { it.name == name } }

            TasteIsland(
                id = bucketId,
                label = label,
                topArtists = topArtists,
                seedTracks = seedTracks,
                keywords = keywords.distinct().take(8),
                weight = totalWeight,
                preferredTimeBucket = prefBucket,
            )
        }.sortedWith(compareByDescending<TasteIsland> { it.weight }.thenBy { it.id })
    }

    fun selectIsland(
        rotationIndex: Int = 0,
        timeBucket: TimeBucket = TimeBucket.current(clock(), timeZone),
        nowMs: Long = clock(),
    ): TasteIsland? {
        val islands = computeIslands(nowMs)
        if (islands.isEmpty()) return null
        val ordered = if (rotationIndex == 0) {
            val timeMatched = islands.filter { it.preferredTimeBucket == timeBucket }
            val rest = islands.filter { it.preferredTimeBucket != timeBucket }
            timeMatched + rest
        } else {
            islands
        }
        val idx = Math.floorMod(rotationIndex, ordered.size)
        return ordered[idx]
    }

    fun buildPromptContext(
        timeBucket: TimeBucket = TimeBucket.current(clock(), timeZone),
        islandRotationIndex: Int = 0,
        nowMs: Long = clock(),
    ): TastePromptContext = synchronized(lock) {
        val islands = computeIslands(nowMs)
        val active = if (islands.isEmpty()) null else {
            val ordered = if (islandRotationIndex == 0) {
                val timeMatched = islands.filter { it.preferredTimeBucket == timeBucket }
                val rest = islands.filter { it.preferredTimeBucket != timeBucket }
                timeMatched + rest
            } else {
                islands
            }
            ordered[Math.floorMod(islandRotationIndex, ordered.size)]
        }

        val topArtists = state.artists.values
            .map { it to effectiveArtistScore(it, timeBucket, nowMs) }
            .filter { it.second > 0.2 }
            .sortedByDescending { it.second }
            .map { it.first.displayName }
            .distinct()
            .take(12)

        val avoid = antiRepeat.recentEntries(nowMs)
            .take(20)
            .map { "${it.artist} - ${it.title}".trim(' ', '-') }
            .filter { it.isNotBlank() }

        TastePromptContext(
            topArtists = topArtists,
            activeIsland = active,
            allIslands = islands,
            recentAvoidList = avoid,
            libraryTrackCount = state.tracks.size,
        )
    }

    fun clear() = synchronized(lock) {
        state = TasteMemoryState()
        antiRepeat.restore(emptyList(), clock())
        storageFile?.delete()
    }

    private fun effectiveArtistScore(
        rec: ArtistAffinityRecord,
        timeBucket: TimeBucket?,
        nowMs: Long,
    ): Double {
        val ageDays = ((nowMs - rec.lastInteractionMs).coerceAtLeast(0L)).toDouble() / DAY_MS
        val recencyMultiplier = if (rec.lastInteractionMs > 0L) 1.0 / (1.0 + ln(1.0 + ageDays / 14.0)) else 0.75
        val bucketBonus = timeBucket?.let { (rec.timeBucketScores[it.name] ?: 0.0) * 0.45 } ?: 0.0
        return rec.passiveScore * recencyMultiplier + rec.libraryScore + bucketBonus
    }

    private fun dominantTimeBucket(rec: ArtistAffinityRecord): TimeBucket? =
        rec.timeBucketScores.maxByOrNull { it.value }?.key
            ?.let { name -> TimeBucket.entries.firstOrNull { it.name == name } }

    private fun findDominantTheme(rec: ArtistAffinityRecord): ThemeDef? {
        var bestTheme: ThemeDef? = null
        var bestScore = 0.0
        val artistLower = rec.displayName.lowercase(Locale.ROOT)
        for (theme in THEME_DEFS) {
            var score = 0.0
            for ((tag, weight) in rec.tagScores) {
                if (theme.keywords.any { kw -> kw in tag }) {
                    score += weight
                }
            }
            if (theme.artistHints.any { hint -> hint in artistLower }) {
                score += 2.5
            }
            if (score > bestScore) {
                bestScore = score
                bestTheme = theme
            }
        }
        return if (bestScore > 0.0) bestTheme else null
    }

    private fun addSampleTrack(rec: ArtistAffinityRecord, artist: String, title: String) {
        if (artist.isBlank() || title.isBlank()) return
        val encoded = "$artist\u0000$title"
        if (encoded !in rec.sampleTracks) {
            rec.sampleTracks += encoded
            if (rec.sampleTracks.size > 6) rec.sampleTracks.removeAt(0)
        }
    }

    private fun extractArtists(raw: String): List<String> {
        val split = raw.split(ARTIST_SPLIT_RE).map { it.trim() }.filter { it.isNotEmpty() }
        return if (split.isEmpty()) listOf(raw.trim()).filter { it.isNotEmpty() } else split.distinct()
    }

    private fun normalizeArtistKey(name: String): String =
        TrackMatcher.normalizeArtists(name).firstOrNull().orEmpty()

    internal fun reloadFromDisk() = synchronized(lock) {
        state = TasteMemoryState()
        antiRepeat.restore(emptyList(), clock())
        loadFromDisk()
    }

    private fun loadFromDisk() {
        val f = storageFile?.takeIf { it.isFile } ?: return
        runCatching {
            val loaded = json.decodeFromString<TasteMemoryState>(f.readText())
            synchronized(lock) {
                state = loaded
                antiRepeat.restore(loaded.antiRepeat, clock())
            }
        }
    }

    private fun saveLocked() {
        val f = storageFile ?: return
        val snapshot = state.copy(
            antiRepeat = antiRepeat.snapshot().toMutableList(),
        )
        runCatching {
            writeTextSafely(f, json.encodeToString(snapshot), sync = false)
        }
    }

    private data class ThemeDef(
        val id: String,
        val label: String,
        val keywords: List<String>,
        val artistHints: List<String> = emptyList(),
    )

    companion object {
        const val COMPLETION_RATIO_THRESHOLD = 0.80
        const val EARLY_SKIP_MS = 15_000L
        const val SUPPRESSION_WINDOW_MS = 48L * 60L * 60L * 1000L
        private const val UNBOUNDED_COMPLETION_MS = 120_000L
        private const val MIN_TRACK_FOR_IMPLICIT_SKIP_MS = 20_000L
        private const val ANTI_REPEAT_MIN_PLAYED_MS = 15_000L
        private const val MID_LISTEN_RATIO = 0.45
        private const val PASSIVE_COMPLETION_TRACK_BOOST = 3.0
        private const val PASSIVE_COMPLETION_ARTIST_BOOST = 2.2
        private const val PASSIVE_MID_LISTEN_BOOST = 0.7
        private const val PASSIVE_REPLAY_BOOST = 1.5
        private const val PASSIVE_REPLAY_ARTIST_BOOST = 1.1
        private const val EARLY_SKIP_TRACK_PENALTY = 2.0
        private const val EARLY_SKIP_ARTIST_PENALTY = 0.6
        private const val DAY_MS = 24.0 * 60.0 * 60.0 * 1000.0

        private val ARTIST_SPLIT_RE = Regex("""\s*(?:,|;|&|•|·)\s*""")
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private val THEME_DEFS = listOf(
            ThemeDef(
                id = "anime_ost",
                label = "Аниме и OST",
                keywords = listOf("anime", "ost", "soundtrack", "opening", "ending", "j-pop", "j-rock", "jpop", "jrock", "аниме", "ост", "game"),
                artistHints = listOf("sawano", "yoasobi", "lisa", "yonezu", "radwimps", "ado", "eve", "aimer", "okabe", "tk from"),
            ),
            ThemeDef(
                id = "synth_electronic",
                label = "Синт и электроника",
                keywords = listOf("synth", "synthwave", "retrowave", "electronic", "electro", "house", "techno", "edm", "cyberpunk", "синт"),
                artistHints = listOf("kavinsky", "daft punk", "carpenter brut", "m83", "justice", "home", "timecop"),
            ),
            ThemeDef(
                id = "chill_focus",
                label = "Фокус и лёгкий вайб",
                keywords = listOf("lofi", "lo-fi", "chill", "ambient", "focus", "study", "work", "instrumental", "acoustic", "piano", "jazz", "фокус", "чилл", "лёгк", "легк"),
                artistHints = listOf("nujabes", "tycho", "bonobo", "khruangbin", "olafur arnalds", "ludovico"),
            ),
            ThemeDef(
                id = "indie_alt",
                label = "Инди и альтернатива",
                keywords = listOf("indie", "alt", "alternative", "dream pop", "shoegaze", "post-punk", "инди", "рок"),
                artistHints = listOf("tame impala", "arctic monkeys", "radiohead", "gorillaz", "mac demarco", "molchat doma", "the strokes"),
            ),
            ThemeDef(
                id = "drive_phonk",
                label = "Драйв и ритм",
                keywords = listOf("phonk", "drive", "drift", "workout", "gym", "metal", "hard", "dnb", "драйв", "спорт", "трениров"),
                artistHints = listOf("dvrst", "kordhell", "pendulum", "prodigy", "metallica", "slipknot"),
            ),
            ThemeDef(
                id = "pop_hiphop",
                label = "Поп, R&B и хип-хоп",
                keywords = listOf("pop", "hip-hop", "hip hop", "rap", "r&b", "trap", "поп", "рэп"),
                artistHints = listOf("weeknd", "kendrick", "drake", "billie eilish", "dua lipa", "frank ocean", "sza", "tyler"),
            ),
        )

        internal fun inferTagsFromText(text: String): List<String> {
            val lower = text.lowercase(Locale.ROOT)
            val tags = ArrayList<String>()
            for (theme in THEME_DEFS) {
                if (theme.keywords.any { it in lower } || theme.artistHints.any { it in lower }) {
                    tags += theme.keywords.first()
                }
            }
            return tags.distinct()
        }
    }
}

/**
 * Process-wide profile-scoped persisted [TasteMemory] store for Orpheus.
 */
object TasteMemoryStore {
    private val byProfile = LinkedHashMap<String, TasteMemory>()

    @Volatile
    private var activeProfileId: String = "default"

    fun init(context: Context = Graph.app, profileId: String = activeProfileId): TasteMemory =
        forProfile(profileId, context)

    fun forProfile(profileId: String, context: Context = Graph.app): TasteMemory {
        val clean = profileId.trim().ifEmpty { "default" }
        synchronized(this) {
            activeProfileId = clean
            return byProfile.getOrPut(clean) {
                val fileName = fileNameForProfile(clean)
                TasteMemory(
                    storageFile = File(context.applicationContext.filesDir, fileName),
                    isPrivateSession = { com.music.spotui.data.local.ListenHistory.privateSession },
                )
            }
        }
    }

    internal fun fileNameForProfile(profileId: String): String {
        val clean = profileId.trim().ifEmpty { "default" }
        val safeName = clean.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return if (clean == "default") "taste_memory.json" else "taste_memory_${safeName}.json"
    }

    fun reloadProfile(profileId: String) = synchronized(this) {
        byProfile[profileId.trim().ifEmpty { "default" }]?.reloadFromDisk()
    }

    fun get(context: Context = Graph.app): TasteMemory =
        forProfile(com.music.spotui.data.local.ListenHistory.currentProfileId(), context)
}
