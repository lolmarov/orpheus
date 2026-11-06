package app.myspoti.host.android

import android.content.Context
import android.content.SharedPreferences

/**
 * The app's own way out to the internet: SOCKS5 or an HTTP proxy, with a user name and a password
 * when the proxy wants them. Stored on the phone, used by [ProxyGate]; nothing here takes the
 * phone's single VPN slot.
 */
class ProxySettings(private val prefs: SharedPreferences) {

    enum class Type { SOCKS5, HTTP }

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    var type: Type
        get() = runCatching { Type.valueOf(prefs.getString(KEY_TYPE, Type.SOCKS5.name)!!) }.getOrDefault(Type.SOCKS5)
        set(value) = prefs.edit().putString(KEY_TYPE, value.name).apply()

    var host: String
        get() = prefs.getString(KEY_HOST, "")!!.trim()
        set(value) = prefs.edit().putString(KEY_HOST, value.trim()).apply()

    var port: Int
        get() = prefs.getInt(KEY_PORT, 1080)
        set(value) = prefs.edit().putInt(KEY_PORT, value).apply()

    var user: String
        get() = prefs.getString(KEY_USER, "")!!
        set(value) = prefs.edit().putString(KEY_USER, value).apply()

    /** Never logged, never shown back: written once, read only to answer the proxy's challenge. */
    var password: String
        get() = prefs.getString(KEY_PASSWORD, "")!!
        set(value) = prefs.edit().putString(KEY_PASSWORD, value).apply()

    /** Ready to be used: a proxy has an address and a port. */
    val usable: Boolean
        get() = enabled && host.isNotEmpty() && port in 1..65535

    /**
     * Hosts that go straight out. A song's own file comes from a music service that is not blocked
     * (and is fast); sending it through a tunnel in another country only makes the download slower.
     */
    fun bypasses(host: String): Boolean {
        val h = host.lowercase()
        return BYPASS.any { h == it || h.endsWith(".$it") }
    }

    /** For the log: no password, ever. */
    fun describe(): String =
        if (!enabled) "off" else "$type $host:$port" + if (user.isEmpty()) "" else " (with a user name)"

    companion object {
        private const val PREF = "proxy_settings"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_TYPE = "type"
        private const val KEY_HOST = "host"
        private const val KEY_PORT = "port"
        private const val KEY_USER = "user"
        private const val KEY_PASSWORD = "password"

        /** Music sources the app downloads from: they answer everywhere, so they skip the tunnel. */
        private val BYPASS = listOf(
            "anandserver.cfd",
            "dzcdn.net",
            "spotifycdn.com",
        )

        fun of(context: Context): ProxySettings =
            ProxySettings(context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE))
    }
}
