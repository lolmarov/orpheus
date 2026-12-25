package app.myspoti.extensions

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Process-wide root HTTP pool and dispatcher so API, metadata, streaming, gateway, and update
 * clients reuse warm TLS sockets (critical under VPN tunnels) and evict stale sockets together
 * on network changes.
 */
object SharedHttp {
    val connectionPool: ConnectionPool = ConnectionPool(16, 5, TimeUnit.MINUTES)

    val dispatcher: Dispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 12
    }

    val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(connectionPool)
            .dispatcher(dispatcher)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun evictIdleConnections() {
        connectionPool.evictAll()
    }
}
