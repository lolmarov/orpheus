package app.myspoti.host.android

import android.content.Context
import android.webkit.WebView
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.Executors

/**
 * One place that decides how the app reaches the internet.
 *
 * When a proxy is set, everything goes through [LocalProxy] on `127.0.0.1`: the WebView by a proxy
 * override, the app's own HTTP clients by a [ProxySelector]. The bridge authenticates upstream (a
 * page cannot), skips the tunnel for music services (they are not blocked), and keeps working when
 * the proxy is changed without rebuilding those clients.
 *
 * When no proxy is set, nothing is overridden: the phone's own route, as before.
 */
object ProxyGate {

    @Volatile private var settings: ProxySettings? = null
    private var bridge: LocalProxy? = null
    private val files = Executors.newSingleThreadExecutor { r -> Thread(r, "proxy-gate").apply { isDaemon = true } }

    /** The stored proxy, for the settings screen. Null before [init]. */
    val current: ProxySettings? get() = settings

    @Synchronized
    fun init(context: Context) {
        if (settings == null) settings = ProxySettings.of(context)
        refresh(context)
    }

    /** Port of the bridge, 0 when it is not running. */
    val port: Int get() = bridge?.port ?: 0

    /** Whether traffic is going through the bridge right now. */
    val active: Boolean get() = bridge?.running == true

    /**
     * (Re)starts the bridge to match the stored settings and points the WebView at it (or clears
     * the override). Call after the settings are saved, and once at start-up.
     */
    @Synchronized
    fun refresh(context: Context) {
        val cfg = settings ?: ProxySettings.of(context).also { settings = it }
        val previous = bridge?.port ?: 0
        runCatching { bridge?.stop() }
        bridge = null
        if (!cfg.usable) {
            if (previous != 0) Logbook.log("proxy: off, traffic goes the phone's own way")
            applyToWebView(context, null)
            return
        }
        val started = runCatching { LocalProxy(cfg).also { it.start() } }
            .onFailure { Logbook.log("proxy: bridge did not start: ${it.message}") }
            .getOrNull()
        bridge = started
        applyToWebView(context, started?.port)
    }

    /**
     * Points every WebView in the process at the bridge. `PROXY_OVERRIDE` is the only way to make a
     * WebView use a proxy at all; it is applied on the main thread, as it must be.
     */
    private fun applyToWebView(context: Context, port: Int?) {
        val app = context.applicationContext
        val task = Runnable {
            runCatching {
                if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.PROXY_OVERRIDE)) {
                    Logbook.log("proxy: this WebView cannot override its proxy (WebView 74+ needed)")
                    return@Runnable
                }
                val controller = androidx.webkit.ProxyController.getInstance()
                if (port == null) {
                    controller.clearProxyOverride(files) { }
                } else {
                    val config = androidx.webkit.ProxyConfig.Builder()
                        .addProxyRule("http://127.0.0.1:$port")
                        .build()
                    controller.setProxyOverride(config, files) { }
                    Logbook.log("proxy: the page goes through 127.0.0.1:$port")
                }
            }.onFailure { Logbook.log("proxy: WebView override failed: ${it.message}") }
        }
        runCatching { android.os.Handler(android.os.Looper.getMainLooper()).post(task) }
            .onFailure { Logbook.log("proxy: no main thread for the override: ${it.message}") }
            .also { app } // keep the reference explicit: the override is process-wide
    }

    private val sharedSelector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI): List<Proxy> {
            val cfg = settings
            val p = bridge?.port ?: 0
            if (cfg == null || !cfg.usable || p == 0) return listOf(Proxy.NO_PROXY)
            val host = uri.host ?: return listOf(Proxy.NO_PROXY)
            // The bridge itself, and anything already local, must never be sent through it.
            if (host == "127.0.0.1" || host == "localhost" || host == "::1") return listOf(Proxy.NO_PROXY)
            // A music service is not blocked: it goes straight (the bridge decides that too, this
            // only saves the hop for the app's own clients).
            if (cfg.bypasses(host)) return listOf(Proxy.NO_PROXY)
            return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", p)))
        }

        override fun connectFailed(uri: URI, sa: SocketAddress, ioe: java.io.IOException) {
            Logbook.log("proxy: could not reach the bridge for ${uri.host}: ${ioe.message}")
        }
    }

    /**
     * For the app's own HTTP clients. Returns a single shared selector instance so clients
     * sharing [app.myspoti.extensions.SharedHttp.connectionPool] also share equal OkHttp
     * addresses and reuse warm TLS connections.
     */
    fun selector(): ProxySelector = sharedSelector
}
