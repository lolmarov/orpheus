package app.myspoti.api

/**
 * What a track's own answers say about it, and nothing else.
 *
 * Every field is a fact the response stated explicitly: a genre the catalog lists for the track
 * or its album, the year the recording was first released (`originalReleaseYear`, never a
 * reissue date), the disc and track numbers the album gives it, the 0..1 popularity, the
 * MusicBrainz recording id, and the two listening flags. Nothing here is guessed from an artist,
 * a user's likes, a row's position or the title: a field stays null when the answer was silent,
 * and callers are expected to show a fact only when it is present.
 */
public data class TrackFacts(
    val genre: String = "",
    val originalYear: Int? = null,
    val disc: Int? = null,
    val position: Int? = null,
    val popularity: Double? = null,
    val recordingMbid: String? = null,
    val backgroundCue: Boolean? = null,
    val hasVocals: Boolean? = null,
    val genreFromAlbum: Boolean = false,
) {
    /** True when nothing at all was learned: such facts are never worth caching. */
    public val isEmpty: Boolean
        get() = genre.isBlank() &&
            originalYear == null &&
            disc == null &&
            position == null &&
            popularity == null &&
            recordingMbid == null &&
            backgroundCue == null &&
            hasVocals == null

    /**
     * These facts with [next] laid over them: a later answer fills the fields this one left
     * empty, and never erases one it already knew. A blank genre never wins.
     */
    public fun mergedWith(next: TrackFacts): TrackFacts {
        val keepNextGenre = next.genre.isNotBlank() && (genre.isBlank() || !next.genreFromAlbum || genreFromAlbum)
        return TrackFacts(
            genre = if (keepNextGenre) next.genre else genre,
            originalYear = next.originalYear ?: originalYear,
            disc = next.disc ?: disc,
            position = next.position ?: position,
            popularity = next.popularity ?: popularity,
            recordingMbid = next.recordingMbid ?: recordingMbid,
            backgroundCue = next.backgroundCue ?: backgroundCue,
            hasVocals = next.hasVocals ?: hasVocals,
            genreFromAlbum = if (keepNextGenre) next.genreFromAlbum else genreFromAlbum,
        )
    }
}

/**
 * The facts already learned, by full track uri ([TrackFacts] come from whichever answer happened
 * to carry them; a screen that only has the uri still wants to show them).
 *
 * Bounded at 3000 entries, least recently read or written evicted first, so a long session cannot
 * grow it without end. Answers merge: two answers that each know a different fact about one track
 * end up with both, and empty facts are skipped rather than stored.
 */
public object TrackFactsCache {

    private const val MAX_ENTRIES = 3000

    private val byUri = object : LinkedHashMap<String, TrackFacts>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackFacts>): Boolean =
            size > MAX_ENTRIES
    }

    @Synchronized
    public fun get(uri: String): TrackFacts? = byUri[uri]

    @Synchronized
    public fun put(uri: String, facts: TrackFacts) {
        val key = uri.trim()
        if (key.isEmpty()) return
        val merged = byUri[key]?.mergedWith(facts) ?: facts
        if (merged.isEmpty) return
        byUri[key] = merged
    }
}
