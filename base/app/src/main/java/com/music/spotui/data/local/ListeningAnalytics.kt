package com.music.spotui.data.local

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

sealed class StatsPeriod {
    data object Last7Days : StatsPeriod()
    data object Last28Days : StatsPeriod()
    data object YearToDate : StatsPeriod()
    data class PastYear(val year: Int) : StatsPeriod()
    data class CustomRange(val from: LocalDate, val to: LocalDate) : StatsPeriod()
}

data class PeriodBounds(
    val from: LocalDate,
    val to: LocalDate,
    val previousFrom: LocalDate,
    val previousTo: LocalDate,
    val isAnnual: Boolean,
)

data class YearTotal(val year: Int, val playedMs: Long, val playCount: Int) {
    val minutes: Long get() = playedMs / 60_000L
}

data class PeriodBar(
    val label: String,
    val from: LocalDate,
    val to: LocalDate,
    val playedMs: Long,
) {
    val minutes: Long get() = playedMs / 60_000L
}

data class RankedItem(
    val key: String,
    val name: String,
    val subtitle: String = "",
    val cover: String = "",
    val playedMs: Long,
    val count: Int,
) {
    val minutes: Long get() = playedMs / 60_000L
}

data class ClipRankItem(
    val trackKey: String,
    val title: String,
    val artist: String,
    val cover: String = "",
    val count: Int,
    val playedMs: Long,
) {
    val minutes: Long get() = playedMs / 60_000L
}

data class GenreItem(
    val name: String,
    val verified: Boolean,
    val playedMs: Long,
    val count: Int,
    val sharePercent: Double,
    val tracks: List<RankedItem>,
) {
    val minutes: Long get() = playedMs / 60_000L
}

data class GenreShift(
    val genre: String,
    val nowPercent: Double,
    val prevPercent: Double,
) {
    val deltaPercent: Double get() = nowPercent - prevPercent
}

data class ArtistDiscovery(
    val artist: String,
    val firstTrackTitle: String,
    val firstDay: String,
    val entryContext: EntryContext,
    val playCount: Int,
)

data class TrackReturn(
    val trackKey: String,
    val artist: String,
    val title: String,
    val count: Int,
    val gapDays: Int,
    val distinctDays: Int,
)

data class ForgottenFavorite(
    val trackKey: String,
    val artist: String,
    val title: String,
    val lastPlayedDate: String,
    val priorCount: Int,
)

data class DjDiscoveryStats(
    val newTracks: Int,
    val liked: Int,
    val backOnAnotherDay: Int,
)

data class HourStat(
    val hour: Int,
    val playedMs: Long,
    val count: Int,
) {
    val minutes: Long get() = playedMs / 60_000L
}

data class DateStat(
    val date: String,
    val playedMs: Long,
    val count: Int,
) {
    val minutes: Long get() = playedMs / 60_000L
}

data class ListeningHabits(
    val activeDays: Int,
    val peakDay: DateStat?,
    val completed90Count: Int,
    val completed90MeasuredCount: Int,
    val repeatPlays: Int,
)

data class ServiceStat(
    val catalog: ListeningCatalog,
    val name: String,
    val playedMs: Long,
    val count: Int,
) {
    val minutes: Long get() = playedMs / 60_000L
}

data class EntryStat(
    val entryContext: EntryContext,
    val name: String,
    val playedMs: Long,
    val count: Int,
) {
    val minutes: Long get() = playedMs / 60_000L
}

data class ListeningCoreResult(
    val music: List<ListeningEvent>,
    val clips: List<ListeningEvent>,
    val returns: List<TrackReturn>,
    val discoveries: List<ArtistDiscovery>,
)

data class ListeningReport(
    val period: PeriodBounds,
    val totalPlayedMs: Long,
    val playCount: Int,
    val uniqueArtists: Int,
    val uniqueTracks: Int,
    val previousPeriodPlayedMs: Long,
    val deltaPercent: Int?,
    val bars: List<PeriodBar>,
    val dailyMinutes: Map<String, Long>,
    val topTracks: List<RankedItem>,
    val topArtists: List<RankedItem>,
    val topAlbums: List<RankedItem>,
    val topClips: List<ClipRankItem>,
    val totalClipMs: Long,
    val genres: List<GenreItem>,
    val hasVerifiedGenres: Boolean,
    val genreTrends: List<GenreShift>,
    val discoveries: List<ArtistDiscovery>,
    val returns: List<TrackReturn>,
    val forgottenFavorites: List<ForgottenFavorite>,
    val djDiscoveries: DjDiscoveryStats,
    val hours: List<HourStat>,
    val dates: List<DateStat>,
    val habits: ListeningHabits,
    val entries: List<EntryStat>,
    val services: List<ServiceStat>,
    val offlinePlayedMs: Long,
    val availablePastYears: List<YearTotal>,
    val earliestRecordedDate: LocalDate?,
) {
    val totalMinutes: Long get() = totalPlayedMs / 60_000L
    val previousPeriodMinutes: Long get() = previousPeriodPlayedMs / 60_000L
    val offlineMinutes: Long get() = offlinePlayedMs / 60_000L
    val totalClipMinutes: Long get() = totalClipMs / 60_000L
}

/**
 * Pure analytics engine implementing Orpheus statistics rules from `PLAN.MD` §7,
 * `listening.js`, `insights.js`, and `history-demo.js`.
 * Never mutates its input lists.
 */
object ListeningAnalytics {

    private const val RETURN_MIN_GAP_DAYS = 30L
    private const val RETURN_WINDOW_DAYS = 7L
    private const val RETURN_MIN_PLAYS = 3
    private const val RETURN_MIN_DISTINCT_DAYS = 2
    private const val FORGOTTEN_MIN_PRIOR_PLAYS = 3
    private const val FORGOTTEN_MIN_UNPLAYED_DAYS = 60L

    fun resolvePeriod(period: StatsPeriod, today: LocalDate): PeriodBounds = when (period) {
        StatsPeriod.Last7Days -> {
            val from = today.minusDays(6)
            PeriodBounds(from, today, from.minusDays(7), from.minusDays(1), isAnnual = false)
        }
        StatsPeriod.Last28Days -> {
            val from = today.minusDays(27)
            PeriodBounds(from, today, from.minusDays(28), from.minusDays(1), isAnnual = false)
        }
        StatsPeriod.YearToDate -> {
            val from = LocalDate.of(today.year, 1, 1)
            val prevFrom = LocalDate.of(today.year - 1, 1, 1)
            val prevTo = today.minusYears(1)
            PeriodBounds(from, today, prevFrom, prevTo, isAnnual = true)
        }
        is StatsPeriod.PastYear -> {
            val from = LocalDate.of(period.year, 1, 1)
            val to = LocalDate.of(period.year, 12, 31)
            PeriodBounds(from, to, LocalDate.of(period.year - 1, 1, 1), LocalDate.of(period.year - 1, 12, 31), isAnnual = true)
        }
        is StatsPeriod.CustomRange -> {
            val spanDays = ChronoUnit.DAYS.between(period.from, period.to) + 1L
            val annual = period.from.monthValue == 1 && period.from.dayOfMonth == 1 &&
                period.from.year == period.to.year && spanDays > 31L
            val prevFrom = if (annual) LocalDate.of(period.from.year - 1, 1, 1) else period.from.minusDays(spanDays.coerceAtLeast(1L))
            val prevTo = if (annual) period.to.minusYears(1) else period.from.minusDays(1)
            PeriodBounds(period.from, period.to, prevFrom, prevTo, isAnnual = annual)
        }
    }

    private fun isYtmEvent(e: ListeningEvent): Boolean =
        e.catalog == ListeningCatalog.YTM || e.trackKey.startsWith("ytmusic:")

    private fun matchesServiceOwner(
        e: ListeningEvent,
        profileId: String?,
        ytmProfileId: String?,
    ): Boolean {
        if (!isYtmEvent(e)) {
            return profileId == null || e.profileId == profileId
        }
        val eventYtmOwner = e.serviceOwnerKey?.trim()?.takeIf { it.isNotBlank() }
            ?: e.profileId.takeIf { it.startsWith("ytm_channel_") || it.startsWith("ytm_") }
        if (ytmProfileId != null) {
            if (eventYtmOwner != null) return eventYtmOwner == ytmProfileId
            return if (ytmProfileId == "default") {
                e.profileId == "default"
            } else {
                profileId == null || e.profileId == profileId || e.profileId == "default"
            }
        }
        if (profileId == null) return true
        if (eventYtmOwner != null && eventYtmOwner != "default") return false
        return e.profileId == profileId || e.profileId == "default"
    }

    /** Deduplicates by [ListeningEvent.eventId] (first occurrence wins) and optionally filters by service owner. */
    fun dedupe(
        events: List<ListeningEvent>,
        profileId: String? = null,
        ytmProfileId: String? = null,
    ): List<ListeningEvent> {
        val owner = ytmProfileId ?: if (profileId != null) ListenHistory.currentYtmAccountKey() else null
        val seen = HashSet<String>(events.size)
        val out = ArrayList<ListeningEvent>(events.size)
        for (e in events) {
            if (!matchesServiceOwner(e, profileId, owner)) continue
            if (e.eventId.isNotBlank() && !seen.add(e.eventId)) continue
            out += e
        }
        return out
    }

    /**
     * Derives available past years strictly from non-empty profile data (newest first).
     * Never zero-fills years before collection started.
     */
    fun availablePastYears(
        events: List<ListeningEvent>,
        profileId: String? = null,
        currentYear: Int = LocalDate.now().year,
        ytmProfileId: String? = null,
    ): List<YearTotal> {
        val uniq = dedupe(events, profileId, ytmProfileId)
        val totals = HashMap<Int, LongArray>() // [playedMs, playCount]
        for (e in uniq) {
            if (!isCountableMusic(e)) continue
            val slices = effectiveSlices(e)
            for (s in slices) {
                val yr = s.localDate.take(4).toIntOrNull() ?: continue
                if (yr >= currentYear || s.playedMs <= 0L) continue
                val acc = totals.getOrPut(yr) { longArrayOf(0L, 0L) }
                acc[0] += s.playedMs
            }
            val startYr = e.localDate.take(4).toIntOrNull()
            if (startYr != null && startYr < currentYear && e.playedMs > 0L) {
                val acc = totals.getOrPut(startYr) { longArrayOf(0L, 0L) }
                acc[1] += 1L
            }
        }
        return totals.entries
            .filter { it.value[0] > 0L || it.value[1] > 0L }
            .sortedByDescending { it.key }
            .map { YearTotal(year = it.key, playedMs = it.value[0], playCount = it.value[1].toInt()) }
    }

    /** Direct Kotlin equivalent of `listening.js`: music, visible official clips, returns, discoveries. */
    fun analyzeListening(
        events: List<ListeningEvent>,
        from: LocalDate,
        to: LocalDate,
        profileId: String? = null,
        ytmProfileId: String? = null,
    ): ListeningCoreResult {
        if (events.isEmpty() || to.isBefore(from)) {
            return ListeningCoreResult(emptyList(), emptyList(), emptyList(), emptyList())
        }
        val fromStr = from.toString()
        val toStr = to.toString()
        val uniq = dedupe(events, profileId, ytmProfileId)

        // All countable music across full known history (including visible official clips promoted to music)
        val music = uniq.mapNotNull { e ->
            when {
                e.kind == EventKind.EPISODE || isEpisodeTrackKey(e.trackKey) -> null
                e.kind == EventKind.MUSIC -> e
                e.isOfficialVisibleClip -> e.copy(kind = EventKind.MUSIC)
                else -> null
            }
        }.sortedWith(compareBy<ListeningEvent> { it.localDate }.thenBy { it.startedAtMs })

        // Visible official clips inside period
        val clips = uniq
            .filter { e -> e.isOfficialVisibleClip && effectiveSlices(e).any { it.localDate >= fromStr && it.localDate <= toStr && it.visibleOfficialClipMs > 0L } }
            .sortedWith(compareBy<ListeningEvent> { it.localDate }.thenBy { it.startedAtMs })

        // Returns ("Снова часто слушаете")
        val perTrack = LinkedHashMap<String, MutableList<ListeningEvent>>()
        val lastBefore = HashMap<String, LocalDate>()
        for (e in music) {
            val k = trackIdentity(e)
            val d = parseDateOrNull(e.localDate) ?: continue
            if (d.isBefore(from)) {
                val prev = lastBefore[k]
                if (prev == null || d.isAfter(prev)) lastBefore[k] = d
                continue
            }
            if (d.isAfter(to)) continue
            perTrack.getOrPut(k) { ArrayList() }.add(e)
        }

        val returns = ArrayList<TrackReturn>()
        for ((k, arr) in perTrack) {
            val lb = lastBefore[k]
            var best: TrackReturn? = null
            val datesParsed = arr.mapNotNull { parseDateOrNull(it.localDate) }
            if (datesParsed.size != arr.size) continue

            for (i in arr.indices) {
                val prior = if (i > 0) datesParsed[i - 1] else lb
                if (prior == null) continue
                val startDate = datesParsed[i]
                val gap = ChronoUnit.DAYS.between(prior, startDate)
                if (gap < RETURN_MIN_GAP_DAYS) continue

                val distinctDates = HashSet<LocalDate>()
                val windowEnd = startDate.plusDays(RETURN_WINDOW_DAYS)
                var j = i
                while (j < arr.size && datesParsed[j].isBefore(windowEnd)) {
                    distinctDates += datesParsed[j]
                    j++
                }
                val countInWindow = j - i
                if (countInWindow < RETURN_MIN_PLAYS || distinctDates.size < RETURN_MIN_DISTINCT_DAYS) continue
                if (best == null || countInWindow >= best.count) {
                    best = TrackReturn(
                        trackKey = k,
                        artist = arr[i].artist,
                        title = arr[i].title,
                        count = countInWindow,
                        gapDays = gap.toInt(),
                        distinctDays = distinctDates.size,
                    )
                }
            }
            if (best != null) returns += best
        }
        returns.sortWith(
            compareByDescending<TrackReturn> { it.count }
                .thenByDescending { it.distinctDays }
                .thenByDescending { it.gapDays },
        )

        // Discoveries ("Новые для вас артисты"): first listen in entire known history up to `to`
        val firstArtist = LinkedHashMap<String, ArtistDiscovery>()
        for (e in music) {
            if (e.localDate > toStr) break
            val primaryArtist = e.artist.ifBlank { e.artists.firstOrNull().orEmpty() }
            if (primaryArtist.isBlank()) continue
            val existing = firstArtist[primaryArtist]
            if (existing == null) {
                firstArtist[primaryArtist] = ArtistDiscovery(
                    artist = primaryArtist,
                    firstTrackTitle = e.title,
                    firstDay = e.localDate,
                    entryContext = e.entryContext,
                    playCount = 1,
                )
            } else {
                firstArtist[primaryArtist] = existing.copy(playCount = existing.playCount + 1)
            }
        }
        val discoveries = firstArtist.values
            .filter { it.firstDay >= fromStr }
            .sortedWith(compareByDescending<ArtistDiscovery> { it.playCount }.thenBy { it.artist })

        return ListeningCoreResult(music = music, clips = clips, returns = returns, discoveries = discoveries)
    }

    /** Builds the full Orpheus statistics report for a period. */
    fun buildReport(
        events: List<ListeningEvent>,
        period: StatsPeriod,
        today: LocalDate = LocalDate.now(),
        profileId: String? = null,
        ytmProfileId: String? = null,
    ): ListeningReport {
        val bounds = resolvePeriod(period, today)
        val fromStr = bounds.from.toString()
        val toStr = bounds.to.toString()
        val prevFromStr = bounds.previousFrom.toString()
        val prevToStr = bounds.previousTo.toString()

        val uniq = dedupe(events, profileId, ytmProfileId)
        val core = analyzeListening(uniq, bounds.from, bounds.to, profileId = null, ytmProfileId = null)
        val pastYears = availablePastYears(uniq, profileId = null, currentYear = today.year, ytmProfileId = null)

        val earliestDate = core.music.firstOrNull()?.let { parseDateOrNull(it.localDate) }

        if (bounds.to.isBefore(bounds.from)) {
            return emptyReport(bounds, pastYears, earliestDate)
        }

        // Accumulators for the selected period
        var totalPlayedMs = 0L
        var offlinePlayedMs = 0L
        var totalClipMs = 0L
        var playCount = 0
        var completed90Count = 0
        var completed90MeasuredCount = 0

        data class BucketAcc(
            val key: String,
            val name: String,
            val subtitle: String = "",
            val cover: String = "",
            var playedMs: Long = 0L,
            var count: Int = 0,
        )

        val trackBuckets = LinkedHashMap<String, BucketAcc>()
        val artistBuckets = LinkedHashMap<String, BucketAcc>()
        val albumBuckets = LinkedHashMap<String, BucketAcc>()
        val serviceBuckets = LinkedHashMap<ListeningCatalog, BucketAcc>()
        val entryBuckets = LinkedHashMap<EntryContext, BucketAcc>()
        val genreBuckets = LinkedHashMap<String, BucketAcc>()
        val genreTrackBuckets = LinkedHashMap<String, LinkedHashMap<String, BucketAcc>>()
        val genreDisplayByKey = HashMap<String, String>()
        val dateBuckets = LinkedHashMap<String, LongArray>() // [playedMs, starts]
        val hourBuckets = Array(24) { longArrayOf(0L, 0L) } // [playedMs, starts]
        var hasVerifiedGenres = false

        // Previous period accumulators (for delta % and genre evolution)
        var prevTotalPlayedMs = 0L
        var prevLegacyOnly = true
        val prevGenreMs = HashMap<String, Long>()
        val nowGenreMs = HashMap<String, Long>()

        fun canonicalGenreKey(label: String): String = label.trim().lowercase(java.util.Locale.ROOT)
        fun displayGenre(label: String): String {
            val k = canonicalGenreKey(label)
            return genreDisplayByKey.getOrPut(k) { label.trim() }
        }

        // A catalog tag may arrive on a later listen. Never infer from title or artist,
        // or propagate a conflicting tag. core.music is already scoped to service owners.
        val knownGenres = mutableMapOf<String, String?>()
        for (event in core.music) {
            val tag = event.verifiedGenre ?: continue
            val key = event.trackKey
            if (key.isBlank()) continue
            if (key !in knownGenres) knownGenres[key] = tag
            else if (!tag.equals(knownGenres[key], ignoreCase = true)) knownGenres[key] = null
        }

        for (e in core.music) {
            val slices = effectiveSlices(e)
            var eventMsInPeriod = 0L
            var eventMsInPrev = 0L

            for (s in slices) {
                if (s.localDate >= fromStr && s.localDate <= toStr) {
                    eventMsInPeriod += s.playedMs
                    val db = dateBuckets.getOrPut(s.localDate) { longArrayOf(0L, 0L) }
                    db[0] += s.playedMs
                    hourBuckets[s.hour.coerceIn(0, 23)][0] += s.playedMs
                } else if (s.localDate >= prevFromStr && s.localDate <= prevToStr) {
                    eventMsInPrev += s.playedMs
                }
            }

            if (eventMsInPrev > 0L) {
                prevTotalPlayedMs += eventMsInPrev
                if (!e.legacy) prevLegacyOnly = false
                val gRaw = e.verifiedGenre ?: knownGenres[e.trackKey] ?: ListeningEvent.UNTAGGED_GENRE
                val gKey = canonicalGenreKey(gRaw)
                displayGenre(gRaw)
                prevGenreMs[gKey] = (prevGenreMs[gKey] ?: 0L) + eventMsInPrev
            }

            val startsInPeriod = e.localDate >= fromStr && e.localDate <= toStr
            if (!startsInPeriod && eventMsInPeriod <= 0L) continue

            totalPlayedMs += eventMsInPeriod
            if (e.offline) offlinePlayedMs += eventMsInPeriod

            if (startsInPeriod) {
                playCount++
                dateBuckets.getOrPut(e.localDate) { longArrayOf(0L, 0L) }[1] += 1L
                hourBuckets[e.startHour.coerceIn(0, 23)][1] += 1L
                if (e.completed90 != null) {
                    completed90MeasuredCount++
                    if (e.completed90) completed90Count++
                }
            }

            val startInc = if (startsInPeriod) 1 else 0

            // Track bucket (stable track identity, never merging homonyms with distinct trackKeys)
            val tKey = trackIdentity(e)
            val tb = trackBuckets.getOrPut(tKey) { BucketAcc(tKey, e.title, e.artist, e.cover) }
            tb.playedMs += eventMsInPeriod
            tb.count += startInc

            // Artist bucket
            val artistKey = e.artist.ifBlank { e.artists.firstOrNull().orEmpty() }
            if (artistKey.isNotBlank()) {
                val ab = artistBuckets.getOrPut(artistKey) { BucketAcc(artistKey, artistKey, "", e.cover) }
                ab.playedMs += eventMsInPeriod
                ab.count += startInc
            }

            // Album bucket
            if (e.album.isNotBlank()) {
                val alKey = "${e.album}\u0000${e.artist}"
                val alb = albumBuckets.getOrPut(alKey) { BucketAcc(alKey, e.album, e.artist, e.cover) }
                alb.playedMs += eventMsInPeriod
                alb.count += startInc
            }

            // Service bucket (offline Spotify still counts in Spotify!)
            val sb = serviceBuckets.getOrPut(e.catalog) { BucketAcc(e.catalog.name, e.catalog.displayName) }
            sb.playedMs += eventMsInPeriod
            sb.count += startInc

            // Entry context bucket
            val eb = entryBuckets.getOrPut(e.entryContext) { BucketAcc(e.entryContext.name, e.entryContext.label) }
            eb.playedMs += eventMsInPeriod
            eb.count += startInc

            // Genre bucket (unverified/empty -> "Без жанра", always kept in total!)
            val verifiedG = e.verifiedGenre ?: knownGenres[e.trackKey]
            if (verifiedG != null) hasVerifiedGenres = true
            val gLabel = verifiedG ?: ListeningEvent.UNTAGGED_GENRE
            val gKey = canonicalGenreKey(gLabel)
            val gName = displayGenre(gLabel)
            val gb = genreBuckets.getOrPut(gKey) { BucketAcc(gKey, gName) }
            gb.playedMs += eventMsInPeriod
            gb.count += startInc
            nowGenreMs[gKey] = (nowGenreMs[gKey] ?: 0L) + eventMsInPeriod

            val perGenreTracks = genreTrackBuckets.getOrPut(gKey) { LinkedHashMap() }
            val gtb = perGenreTracks.getOrPut(tKey) { BucketAcc(tKey, e.title, e.artist, e.cover) }
            gtb.playedMs += eventMsInPeriod
            gtb.count += startInc
        }

        // Top official visible clips (sorted by count desc, then mins desc — exact match to insights.js)
        data class ClipAcc(val key: String, val title: String, val artist: String, val cover: String, var count: Int = 0, var ms: Long = 0L)
        val clipMap = LinkedHashMap<String, ClipAcc>()
        for (c in core.clips) {
            val clipMs = effectiveSlices(c)
                .filter { it.localDate >= fromStr && it.localDate <= toStr }
                .sumOf { it.visibleOfficialClipMs.coerceIn(0L, it.playedMs.coerceAtLeast(0L)) }
                .coerceAtMost(c.effectiveClipMs)
            if (clipMs <= 0L) continue
            totalClipMs += clipMs
            val k = trackIdentity(c)
            val acc = clipMap.getOrPut(k) { ClipAcc(k, c.title, c.artist, c.cover) }
            acc.count += 1
            acc.ms += clipMs
        }
        val topClips = clipMap.values
            .sortedWith(compareByDescending<ClipAcc> { it.count }.thenByDescending { it.ms })
            .map { ClipRankItem(it.key, it.title, it.artist, it.cover, it.count, it.ms) }

        // Genre trends (exact match to insights.js: "Без жанра"/unknown in total denominator, excluded from shifts)
        val untaggedKey = canonicalGenreKey(ListeningEvent.UNTAGGED_GENRE)
        val genreTrends = if (prevTotalPlayedMs > 0L && totalPlayedMs > 0L) {
            val allGenres = (nowGenreMs.keys + prevGenreMs.keys)
                .filter { it != untaggedKey && it.isNotBlank() && it != "unknown" }
            allGenres.map { gKey ->
                val nowPct = ((nowGenreMs[gKey] ?: 0L).toDouble() / totalPlayedMs.toDouble()) * 100.0
                val prevPct = ((prevGenreMs[gKey] ?: 0L).toDouble() / prevTotalPlayedMs.toDouble()) * 100.0
                GenreShift(genre = genreDisplayByKey[gKey] ?: gKey, nowPercent = nowPct, prevPercent = prevPct)
            }.sortedByDescending { abs(it.nowPercent - it.prevPercent) }
                .take(3)
        } else {
            emptyList()
        }

        // Forgotten favorites ("Забытые любимые"): active like before `from`, >=3 plays before `from`, 0 in period, >=60d since last play
        val forgotten = computeForgottenFavorites(core.music, bounds.from, bounds.to)

        // AI DJ discoveries ("Находки ИИ DJ")
        val djStats = computeDjDiscoveries(core.music, bounds.from, bounds.to)

        // Previous period delta % — omit when previous base is 0 or unmeasured/incomplete
        val hasComparablePrevBase = prevTotalPlayedMs > 0L &&
            (earliestDate == null || !earliestDate.isAfter(bounds.previousTo)) &&
            !(prevLegacyOnly && core.music.any { !it.legacy && it.localDate >= fromStr && it.localDate <= toStr })
        val deltaPercent = if (hasComparablePrevBase && totalPlayedMs > 0L) {
            (((totalPlayedMs.toDouble() / prevTotalPlayedMs.toDouble()) - 1.0) * 100.0).roundToInt()
        } else {
            null
        }

        // Bars: 7 daily (7d), 4 weekly (28d), 12 monthly (YTD/PastYear), or daily for custom
        val bars = buildBars(period, bounds, dateBuckets)

        val sortedDates = dateBuckets.entries
            .filter { it.value[0] > 0L || it.value[1] > 0L }
            .sortedByDescending { it.value[0] }
            .map { DateStat(it.key, it.value[0], it.value[1].toInt()) }

        val dailyMinutes = dateBuckets.entries.associate { it.key to (it.value[0] / 60_000L) }

        val hours = (0..23).map { h ->
            HourStat(hour = h, playedMs = hourBuckets[h][0], count = hourBuckets[h][1].toInt())
        }

        val sortedTracks = trackBuckets.values
            .sortedWith(compareByDescending<BucketAcc> { it.playedMs })
            .map { RankedItem(it.key, it.name, it.subtitle, it.cover, it.playedMs, it.count) }
        val sortedArtists = artistBuckets.values
            .sortedWith(compareByDescending<BucketAcc> { it.playedMs })
            .map { RankedItem(it.key, it.name, it.subtitle, it.cover, it.playedMs, it.count) }
        val sortedAlbums = albumBuckets.values
            .sortedWith(compareByDescending<BucketAcc> { it.playedMs })
            .map { RankedItem(it.key, it.name, it.subtitle, it.cover, it.playedMs, it.count) }

        val sortedGenres = genreBuckets.values
            .sortedWith(compareByDescending<BucketAcc> { it.playedMs })
            .map { g ->
                val share = if (totalPlayedMs > 0L) (g.playedMs.toDouble() / totalPlayedMs.toDouble()) * 100.0 else 0.0
                val gTracks = genreTrackBuckets[g.key]?.values
                    ?.sortedByDescending { it.playedMs }
                    ?.map { RankedItem(it.key, it.name, it.subtitle, it.cover, it.playedMs, it.count) }
                    .orEmpty()
                GenreItem(
                    name = g.name,
                    verified = g.name != ListeningEvent.UNTAGGED_GENRE,
                    playedMs = g.playedMs,
                    count = g.count,
                    sharePercent = share,
                    tracks = gTracks,
                )
            }

        val sortedServices = serviceBuckets.entries
            .sortedByDescending { it.value.playedMs }
            .map { ServiceStat(it.key, it.value.name, it.value.playedMs, it.value.count) }

        val sortedEntries = entryBuckets.entries
            .sortedByDescending { it.value.playedMs }
            .map { EntryStat(it.key, it.value.name, it.value.playedMs, it.value.count) }

        val habits = ListeningHabits(
            activeDays = sortedDates.size,
            peakDay = sortedDates.firstOrNull(),
            completed90Count = completed90Count,
            completed90MeasuredCount = completed90MeasuredCount,
            repeatPlays = (playCount - sortedTracks.size).coerceAtLeast(0),
        )

        return ListeningReport(
            period = bounds,
            totalPlayedMs = totalPlayedMs,
            playCount = playCount,
            uniqueArtists = sortedArtists.size,
            uniqueTracks = sortedTracks.size,
            previousPeriodPlayedMs = prevTotalPlayedMs,
            deltaPercent = deltaPercent,
            bars = bars,
            dailyMinutes = dailyMinutes,
            topTracks = sortedTracks,
            topArtists = sortedArtists,
            topAlbums = sortedAlbums,
            topClips = topClips,
            totalClipMs = totalClipMs,
            genres = sortedGenres,
            hasVerifiedGenres = hasVerifiedGenres,
            genreTrends = genreTrends,
            discoveries = core.discoveries,
            returns = core.returns,
            forgottenFavorites = forgotten,
            djDiscoveries = djStats,
            hours = hours,
            dates = sortedDates,
            habits = habits,
            entries = sortedEntries,
            services = sortedServices,
            offlinePlayedMs = offlinePlayedMs,
            availablePastYears = pastYears,
            earliestRecordedDate = earliestDate,
        )
    }

    private fun computeForgottenFavorites(
        music: List<ListeningEvent>,
        from: LocalDate,
        to: LocalDate,
    ): List<ForgottenFavorite> {
        data class TrackAcc(
            val key: String,
            val artist: String,
            val title: String,
            var before: Int = 0,
            var likedBefore: Boolean = false,
            var lastDate: LocalDate? = null,
            var inPeriod: Boolean = false,
        )
        val map = LinkedHashMap<String, TrackAcc>()
        for (e in music) {
            val d = parseDateOrNull(e.localDate) ?: continue
            if (d.isAfter(to)) continue
            val k = trackIdentity(e)
            val s = map.getOrPut(k) { TrackAcc(k, e.artist, e.title) }
            if (d.isBefore(from)) {
                s.before += 1
                if (s.lastDate == null || d.isAfter(s.lastDate)) s.lastDate = d
                if (e.liked) s.likedBefore = true
            } else {
                s.inPeriod = true
            }
        }
        return map.values
            .filter { s ->
                val last = s.lastDate ?: return@filter false
                s.likedBefore && s.before >= FORGOTTEN_MIN_PRIOR_PLAYS && !s.inPeriod &&
                    ChronoUnit.DAYS.between(last, to) >= FORGOTTEN_MIN_UNPLAYED_DAYS
            }
            .sortedByDescending { it.before }
            .map { ForgottenFavorite(it.key, it.artist, it.title, it.lastDate.toString(), it.before) }
    }

    private fun computeDjDiscoveries(
        music: List<ListeningEvent>,
        from: LocalDate,
        to: LocalDate,
    ): DjDiscoveryStats {
        val seen = HashSet<String>()
        val djDays = LinkedHashMap<String, MutableSet<String>>()
        for (e in music) {
            val d = parseDateOrNull(e.localDate) ?: continue
            if (d.isAfter(to)) continue
            val k = trackIdentity(e)
            if (seen.add(k)) {
                if (e.entryContext == EntryContext.AI_DJ && !d.isBefore(from)) {
                    djDays[k] = HashSet()
                }
            }
        }
        val liked = HashSet<String>()
        for (e in music) {
            val d = parseDateOrNull(e.localDate) ?: continue
            if (d.isBefore(from) || d.isAfter(to)) continue
            val k = trackIdentity(e)
            val days = djDays[k] ?: continue
            days += e.localDate
            if (e.liked) liked += k
        }
        val back = djDays.values.count { it.size >= 2 }
        return DjDiscoveryStats(newTracks = djDays.size, liked = liked.size, backOnAnotherDay = back)
    }

    private fun buildBars(
        period: StatsPeriod,
        bounds: PeriodBounds,
        dateBuckets: Map<String, LongArray>,
    ): List<PeriodBar> = when {
        bounds.isAnnual || period is StatsPeriod.YearToDate || period is StatsPeriod.PastYear -> {
            val year = bounds.from.year
            (1..12).map { month ->
                val mStart = LocalDate.of(year, month, 1)
                val mEnd = mStart.withDayOfMonth(mStart.lengthOfMonth())
                val prefix = "%04d-%02d-".format(year, month)
                val ms = dateBuckets.entries.filter { it.key.startsWith(prefix) }.sumOf { it.value[0] }
                PeriodBar(label = MONTH_SHORT_RU[month - 1], from = mStart, to = mEnd, playedMs = ms)
            }
        }
        period is StatsPeriod.Last28Days -> {
            (0 until 4).map { weekIdx ->
                val wStart = bounds.from.plusDays(weekIdx * 7L)
                val wEnd = minOf(bounds.to, wStart.plusDays(6))
                var ms = 0L
                var cur = wStart
                while (!cur.isAfter(wEnd)) {
                    ms += dateBuckets[cur.toString()]?.get(0) ?: 0L
                    cur = cur.plusDays(1)
                }
                PeriodBar(label = "${wStart.dayOfMonth}–${wEnd.dayOfMonth}", from = wStart, to = wEnd, playedMs = ms)
            }
        }
        else -> {
            val out = ArrayList<PeriodBar>()
            var cur = bounds.from
            while (!cur.isAfter(bounds.to)) {
                val ms = dateBuckets[cur.toString()]?.get(0) ?: 0L
                out += PeriodBar(label = cur.toString(), from = cur, to = cur, playedMs = ms)
                cur = cur.plusDays(1)
            }
            out
        }
    }

    private fun emptyReport(
        bounds: PeriodBounds,
        pastYears: List<YearTotal>,
        earliestDate: LocalDate?,
    ) = ListeningReport(
        period = bounds,
        totalPlayedMs = 0L,
        playCount = 0,
        uniqueArtists = 0,
        uniqueTracks = 0,
        previousPeriodPlayedMs = 0L,
        deltaPercent = null,
        bars = emptyList(),
        dailyMinutes = emptyMap(),
        topTracks = emptyList(),
        topArtists = emptyList(),
        topAlbums = emptyList(),
        topClips = emptyList(),
        totalClipMs = 0L,
        genres = emptyList(),
        hasVerifiedGenres = false,
        genreTrends = emptyList(),
        discoveries = emptyList(),
        returns = emptyList(),
        forgottenFavorites = emptyList(),
        djDiscoveries = DjDiscoveryStats(0, 0, 0),
        hours = (0..23).map { HourStat(it, 0L, 0) },
        dates = emptyList(),
        habits = ListeningHabits(0, null, 0, 0, 0),
        entries = emptyList(),
        services = emptyList(),
        offlinePlayedMs = 0L,
        availablePastYears = pastYears,
        earliestRecordedDate = earliestDate,
    )

    private fun isCountableMusic(e: ListeningEvent): Boolean =
        e.kind != EventKind.EPISODE && !isEpisodeTrackKey(e.trackKey) && (e.kind == EventKind.MUSIC || e.isOfficialVisibleClip)

    private fun effectiveSlices(e: ListeningEvent): List<TimeSlice> =
        if (e.slices.isNotEmpty()) e.slices
        else listOf(TimeSlice(e.localDate, e.startHour, e.playedMs, e.effectiveClipMs))

    private fun trackIdentity(e: ListeningEvent): String =
        e.trackKey.ifBlank { "${e.artist}\u0000${e.title}" }

    private fun parseDateOrNull(iso: String): LocalDate? =
        runCatching { LocalDate.parse(iso) }.getOrNull()

    private val MONTH_SHORT_RU = listOf("Я", "Ф", "М", "А", "М", "И", "И", "А", "С", "О", "Н", "Д")
}
