package com.music.spotui.data.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.music.spotui.data.DataSaver
import com.music.spotui.di.OfflineSwitchController
import java.net.HttpURLConnection
import java.net.URL
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure burst detector for WebView Spotify/CDN network errors: catches dead VPNs and dropped
 * underlying Wi-Fi/cellular transports immediately without waiting for Android's tunnel timeout.
 */
internal class NetworkErrorBurst(
    private val windowMs: Long = 4_000L,
    private val threshold: Int = 2,
) {
    private val timestamps = ArrayDeque<Long>()

    fun isHardOfflineError(errorDesc: String): Boolean =
        "ERR_INTERNET_DISCONNECTED" in errorDesc ||
            "ERR_ADDRESS_UNREACHABLE" in errorDesc ||
            "ERR_NAME_NOT_RESOLVED" in errorDesc

    fun record(host: String, errorDesc: String, nowMs: Long): Boolean {
        if (isHardOfflineError(errorDesc)) {
            return true
        }
        if (host.startsWith("audio-") && host.contains("spotifycdn.com")) {
            return true
        }
        while (timestamps.isNotEmpty() && nowMs - timestamps.first() > windowMs) {
            timestamps.removeFirst()
        }
        timestamps.addLast(nowMs)
        return timestamps.size >= threshold
    }

    fun reset() = timestamps.clear()
}

/**
 * Unified connectivity monitor combining:
 * 1) OS default network + VPN transport changes
 * 2) Underlying physical Wi-Fi / Cellular network changes (catches Wi-Fi drop while VPN stays up)
 * 3) Real-time WebView Spotify/CDN network errors
 * 4) Fast HTTPS probe against apresolve.spotify.com (through ProxyGate if configured)
 */
object NetworkMonitor {
    private const val PROBE_URL = "https://apresolve.spotify.com/"
    private const val LOSS_DEBOUNCE_MS = 1_500L
    private const val PROBE_TIMEOUT_MS = 4_000
    private const val PROBE_COOLDOWN_MS = 1_500L
    private const val PROBE_FAIL_THRESHOLD = 2
    private const val RETRY_FAILED_PROBE_MS = 800L
    private const val FOLLOWUP_PROBE_MS = 1_500L
    private const val RECOVERY_POLL_MS = 3_000L

    private val main = Handler(Looper.getMainLooper())
    private val probeExecutor = Executors.newSingleThreadExecutor()
    private val probeInFlight = AtomicBoolean(false)
    private val pendingForceProbe = AtomicBoolean(false)
    private val burstLock = Any()
    private val errorBurst = NetworkErrorBurst()
    private val onlineState = mutableStateOf(true)
    val online: State<Boolean> get() = onlineState

    /** Invoked off the main thread whenever connectivity transitions back to ONLINE. */
    @Volatile var onNetworkRestored: (() -> Unit)? = null

    /** Effective online status combining connectivity, Spotify reachability, and Data Saver. */
    val isEffectivelyOnline: Boolean get() = onlineState.value && !DataSaver.active

    @Volatile var isInitialized: Boolean = false
        private set

    @Volatile private var osHasInternet = true
    @Volatile private var spotifyReachable = true
    @Volatile private var lastVpnActive: Boolean? = null
    @Volatile private var lastProbeAt = 0L
    @Volatile private var consecutiveProbeFailures = 0

    private lateinit var appContext: Context
    private var cm: ConnectivityManager? = null

    private val pendingLoss = Runnable {
        if (!hasInternetCapability()) {
            osHasInternet = false
            updateEffectiveOnline("default network lost")
        }
    }

    private val delayedProbe = Runnable {
        if (!onlineState.value) probeSpotifyNow(force = true)
    }

    private val retryFailedProbe = Runnable {
        if (onlineState.value && osHasInternet) probeSpotifyNow(force = true)
    }

    private val recoveryPoll = object : Runnable {
        override fun run() {
            if (onlineState.value) return
            if (hasInternetCapability()) {
                probeSpotifyNow(force = true)
            }
            if (!onlineState.value) {
                main.postDelayed(this, RECOVERY_POLL_MS)
            }
        }
    }

    private fun scheduleProbeWithFollowup() {
        probeSpotifyNow(force = true)
        main.removeCallbacks(delayedProbe)
        main.postDelayed(delayedProbe, FOLLOWUP_PROBE_MS)
    }

    fun init(context: Context) {
        if (isInitialized) return
        isInitialized = true
        appContext = context.applicationContext
        cm = appContext.getSystemService(ConnectivityManager::class.java)
        val manager = cm
        val caps = manager?.let { m -> m.activeNetwork?.let(m::getNetworkCapabilities) }
        osHasInternet = if (manager == null) true else caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: false
        lastVpnActive = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        onlineState.value = osHasInternet
        manager ?: return
        runCatching {
            manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    main.removeCallbacks(pendingLoss)
                    val netCaps = manager.getNetworkCapabilities(network)
                    osHasInternet = netCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: false
                    lastVpnActive = netCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    if (osHasInternet) scheduleProbeWithFollowup()
                    else main.post { updateEffectiveOnline("default network available (no internet capability)") }
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    val hasNet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    val vpnNow = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    val vpnChanged = lastVpnActive != null && lastVpnActive != vpnNow
                    lastVpnActive = vpnNow
                    if (hasNet) {
                        main.removeCallbacks(pendingLoss)
                        osHasInternet = true
                        if (onlineState.value) main.post { updateEffectiveOnline("capabilities changed") }
                        if (!onlineState.value || vpnChanged || !spotifyReachable) scheduleProbeWithFollowup()
                    } else {
                        scheduleLossCheck()
                    }
                }

                override fun onLost(network: Network) {
                    lastVpnActive = hasVpnTransport()
                    scheduleLossCheck()
                }
            })
        }
        // Also watch underlying physical transports: when Wi-Fi disconnects while a VPN tunnel
        // stays alive briefly, Android's default network does not always fire onLost immediately.
        runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .build()
            manager.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scheduleProbeWithFollowup()
                }

                override fun onLost(network: Network) {
                    probeSpotifyNow(force = true)
                }
            })
        }
        if (osHasInternet) probeSpotifyNow(force = true)
    }

    /** Re-evaluates OS connectivity and triggers a Spotify probe if online. */
    fun refresh() {
        osHasInternet = hasInternetCapability()
        lastVpnActive = hasVpnTransport()
        if (Looper.myLooper() == Looper.getMainLooper()) updateEffectiveOnline("refresh")
        else main.post { updateEffectiveOnline("refresh") }
        if (osHasInternet) probeSpotifyNow()
    }

    /** Re-checks connectivity immediately when the app returns to the foreground. */
    fun onAppForegrounded() {
        if (!isInitialized) return
        osHasInternet = hasInternetCapability()
        lastVpnActive = hasVpnTransport()
        if (!osHasInternet && onlineState.value) {
            updateEffectiveOnline("foreground: no internet")
        } else if (osHasInternet) {
            probeSpotifyNow(force = !onlineState.value)
        }
    }

    /** Called by WebView on network errors: hard errors trip offline at once; transient resets probe first. */
    fun onWebViewNetworkError(host: String, errorDesc: String) {
        if (!isInitialized || !onlineState.value) return
        val hard = synchronized(burstLock) { errorBurst.isHardOfflineError(errorDesc) }
        val triggered = synchronized(burstLock) {
            errorBurst.record(host, errorDesc, SystemClock.elapsedRealtime())
        }
        if (!triggered) return
        if (hard) {
            spotifyReachable = false
            app.myspoti.host.android.Logbook.log("connectivity: WebView error ($host: $errorDesc) -> probing/offline")
            main.post {
                updateEffectiveOnline("webview error: $errorDesc")
                if (osHasInternet) probeSpotifyNow(force = true)
            }
        } else {
            // Transient resets (e.g. ERR_CONNECTION_RESET / ERR_CONNECTION_CLOSED) verify via probe
            // first rather than immediately flapping OFFLINE <-> ONLINE on background WebView sockets.
            if (osHasInternet) probeSpotifyNow(force = false)
        }
    }

    /** Probes whether Spotify is actually reachable over the current network/proxy. */
    fun probeSpotifyNow(force: Boolean = false) {
        if (!isInitialized) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastProbeAt < PROBE_COOLDOWN_MS) return
        if (!probeInFlight.compareAndSet(false, true)) {
            if (force) pendingForceProbe.set(true)
            return
        }
        lastProbeAt = now
        probeExecutor.execute {
            try {
                val hasNet = hasInternetCapability()
                osHasInternet = hasNet
                if (!hasNet) {
                    main.post { updateEffectiveOnline("no internet capability") }
                    return@execute
                }
                val reachable = checkSpotifyReachable()
                if (reachable) {
                    consecutiveProbeFailures = 0
                    main.removeCallbacks(retryFailedProbe)
                    synchronized(burstLock) { errorBurst.reset() }
                    spotifyReachable = true
                    main.post { updateEffectiveOnline("probe ok") }
                } else {
                    consecutiveProbeFailures++
                    if (onlineState.value && osHasInternet && consecutiveProbeFailures < PROBE_FAIL_THRESHOLD) {
                        app.myspoti.host.android.Logbook.log(
                            "connectivity: probe failed ($consecutiveProbeFailures/$PROBE_FAIL_THRESHOLD), retrying",
                        )
                        main.removeCallbacks(retryFailedProbe)
                        main.postDelayed(retryFailedProbe, RETRY_FAILED_PROBE_MS)
                    } else {
                        spotifyReachable = false
                        main.post { updateEffectiveOnline("probe failed") }
                    }
                }
            } finally {
                probeInFlight.set(false)
                if (pendingForceProbe.compareAndSet(true, false)) {
                    probeSpotifyNow(force = true)
                }
            }
        }
    }

    fun notifySpotifyReachable() {
        synchronized(burstLock) { errorBurst.reset() }
        if (!spotifyReachable) {
            spotifyReachable = true
            main.post { updateEffectiveOnline("spotify api ready") }
        }
    }

    fun notifySpotifyUnreachable() {
        if (spotifyReachable) {
            spotifyReachable = false
            main.post { updateEffectiveOnline("spotify api unreachable") }
        }
    }

    private fun checkSpotifyReachable(): Boolean {
        if (DataSaver.active) return false
        var conn: HttpURLConnection? = null
        return try {
            val proxy = runCatching {
                app.myspoti.host.android.ProxyGate.selector().select(java.net.URI(PROBE_URL)).firstOrNull()
            }.getOrNull() ?: java.net.Proxy.NO_PROXY
            conn = (URL(PROBE_URL).openConnection(proxy) as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = PROBE_TIMEOUT_MS
                readTimeout = PROBE_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            val code = conn.responseCode
            code in 200..299
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun scheduleLossCheck() {
        main.removeCallbacks(pendingLoss)
        main.postDelayed(pendingLoss, LOSS_DEBOUNCE_MS)
    }

    private fun hasInternetCapability(): Boolean {
        val manager = cm ?: return true
        val active = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun hasVpnTransport(): Boolean {
        val manager = cm ?: return false
        val active = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun updateEffectiveOnline(reason: String) {
        val nowOnline = osHasInternet && spotifyReachable
        val prev = onlineState.value
        if (!nowOnline) {
            main.removeCallbacks(recoveryPoll)
            main.postDelayed(recoveryPoll, RECOVERY_POLL_MS)
        } else {
            consecutiveProbeFailures = 0
            main.removeCallbacks(retryFailedProbe)
            main.removeCallbacks(recoveryPoll)
            main.removeCallbacks(delayedProbe)
        }
        if (prev == nowOnline) return
        onlineState.value = nowOnline
        app.myspoti.host.android.Logbook.log("connectivity: ${if (nowOnline) "ONLINE" else "OFFLINE"} ($reason)")
        if (nowOnline) {
            probeExecutor.execute {
                runCatching { onNetworkRestored?.invoke() }
                runCatching { OfflineDownloader.resumeOnNetworkRestored() }
                runCatching { PodcastDownloader.resumeOnNetworkRestored() }
            }
        } else {
            OfflineDownloader.pauseOnNetworkLoss()
            PodcastDownloader.pauseOnNetworkLoss()
        }
        OfflineSwitchController.onConnectivityChanged(nowOnline)
    }
}
