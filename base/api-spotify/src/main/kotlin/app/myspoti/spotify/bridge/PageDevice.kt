package app.myspoti.spotify.bridge

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the page's playback device has joined Spotify Connect since the page last loaded. A new
 * page says "ready" before that: a command sent then is refused (log seen: a play 0.3 s after
 * "ready", answered DEVICE_NOT_FOUND, the device's join coming 0.3 s later). The host reports the
 * join (the page's connect-state PUT answered); the player and the bridge report a page going away.
 */
object PageDevice {
    private val _joined = MutableStateFlow(false)
    /** The current page's device has joined. */
    val joined: StateFlow<Boolean> = _joined.asStateFlow()

    /** Monotonic page generation bumped every time the page goes away. */
    @Volatile var pageGen: Long = 0L
        private set

    /** A join was reported once in this process: the host reports them, so [joined] can be waited for. */
    @Volatile var reported = false
        private set

    /** Marks that the host actively reports connect-state joins for this process. */
    fun enableJoinTracking() { reported = true }

    /** The page's device joined Spotify Connect (its connect-state PUT was answered 2xx). */
    fun joined() { reported = true; _joined.value = true }

    /** Marks the device unjoined if [gen] still matches the current page generation. */
    fun invalidateJoined(gen: Long = pageGen) {
        if (gen == pageGen) _joined.value = false
    }

    /**
     * When a playback command was last answered DEVICE_NOT_FOUND (0: never). The page's own call
     * answers "ok" before its Connect command goes out, so the refusal reaches only the host's relay.
     */
    @Volatile var commandLostAt = 0L
        private set

    /** A playback command targeting this local device was answered 404 DEVICE_NOT_FOUND. */
    fun commandLost() = commandLost(System.currentTimeMillis(), pageGen)

    fun commandLost(now: Long, gen: Long = pageGen) {
        if (gen == pageGen) {
            commandLostAt = now
            _joined.value = false
        }
    }

    /** True when a command URL targets [selfDeviceId] (or no `/to/<id>` segment is present yet). */
    fun isLocalDeviceCommand(url: String, selfDeviceId: String?): Boolean {
        val marker = "/to/"
        val idx = url.indexOf(marker)
        if (idx < 0) return true
        val target = url.substring(idx + marker.length).substringBefore('?').substringBefore('/').trim()
        if (target.isEmpty()) return true
        val local = selfDeviceId?.trim().orEmpty()
        if (local.isEmpty()) return true
        return target == local
    }

    /** The page is going away (a reload asked for or started): its device is not one to command. */
    fun pageGone() { pageGen++; _joined.value = false; PageAuth.pageGone() }

    /** Resets process-wide state between unit tests. */
    internal fun resetForTests() {
        pageGen = 0L
        reported = false
        commandLostAt = 0L
        _joined.value = false
    }
}
