package app.myspoti.spotify.report

/**
 * `401` answers Spotify gives the page after the phone's network changed.
 *
 * The page looks alive in that state — it answers `bridge.version` in a millisecond, its media
 * element reports `ready=2`, and it keeps asking for audio — but every request it makes is
 * refused, so no licence arrives and the song stands at the same second. Nothing repairs that in
 * place: what broke is the page's token provider (seen in a report: `Token provider error`,
 * then hundreds of `401` on `melody/v1/msg/batch` and `audio-…spotifycdn.com` resetting). The one
 * repair that works is a fresh page, which is what the player does once [recent] says it is needed.
 *
 * Events come from the host's relay; nothing here holds a token, an id or an address.
 */
object Auth401 {
    /** A monotonic clock in ms (replaced in tests). */
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    @Volatile private var lastAt = 0L
    private val total = java.util.concurrent.atomic.AtomicInteger(0)

    /** One request came back `401`: the page's own token is not accepted any more. */
    fun failed() {
        lastAt = clock()
        total.incrementAndGet()
    }

    /** A `401` this recently: repairing the song in place is pointless. */
    fun recent(withinMs: Long): Boolean {
        val at = lastAt
        return at != 0L && clock() - at <= withinMs
    }

    /** When the last `401` was (0 when none), for a caller comparing it with its own moment. */
    fun lastAt(): Long = lastAt

    fun seen(): Int = total.get()

    fun clear() {
        lastAt = 0L
        total.set(0)
    }
}
