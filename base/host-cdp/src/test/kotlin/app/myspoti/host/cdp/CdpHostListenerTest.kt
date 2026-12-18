package app.myspoti.host.cdp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import okhttp3.WebSocket
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicReference

class CdpHostListenerTest {

    private fun fakeWebSocket(
        onClose: (Int, String?) -> Unit = { _, _ -> },
    ): WebSocket = Proxy.newProxyInstance(
        WebSocket::class.java.classLoader,
        arrayOf(WebSocket::class.java),
    ) { _, method, args ->
        when (method.name) {
            "send" -> true
            "close" -> {
                onClose(args?.getOrNull(0) as? Int ?: 1000, args?.getOrNull(1) as? String)
                true
            }
            "cancel" -> Unit
            "queueSize" -> 0L
            "request" -> throw UnsupportedOperationException()
            else -> null
        }
    } as WebSocket

    @Test
    fun gapD10_onClosingFailsPendingRequestsAndAcknowledgesClose() = runBlocking {
        val listener = CdpHost.Listener()
        val closedPair = AtomicReference<Pair<Int, String?>?>()
        val ws = fakeWebSocket { code, reason -> closedPair.set(code to reason) }

        val failure = CompletableDeferred<Throwable>()
        val job = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                listener.send(ws, "Runtime.evaluate", buildJsonObject {})
            } catch (t: Throwable) {
                failure.complete(t)
            }
        }

        listener.onClosing(ws, 1001, "tab closed")

        val err = withTimeout(2_000) { failure.await() }
        job.join()
        assertTrue(err.message.orEmpty().contains("closing"))
        assertEquals(1001 to "tab closed", closedPair.get())
    }

    @Test
    fun gapD10_onClosedFailsPendingAndRejectsSubsequentSendCalls() = runBlocking {
        val listener = CdpHost.Listener()
        val ws = fakeWebSocket()

        val failure = CompletableDeferred<Throwable>()
        val job = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                listener.send(ws, "Page.reload", buildJsonObject {})
            } catch (t: Throwable) {
                failure.complete(t)
            }
        }

        listener.onClosed(ws, 1000, "bye")

        val err = withTimeout(2_000) { failure.await() }
        job.join()
        assertTrue(err.message.orEmpty().contains("closed"))

        val postCloseErr = runCatching {
            withTimeout(2_000) { listener.send(ws, "Runtime.enable", buildJsonObject {}) }
        }.exceptionOrNull()
        assertTrue(postCloseErr != null)
    }

    @Test
    fun audit17_reloadArmsLoadWaiterBeforeSendSoFastLoadEventDoesNotHang() = runBlocking {
        val listener = CdpHost.Listener()
        lateinit var ws: WebSocket
        ws = Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java),
        ) { _, method, args ->
            when (method.name) {
                "send" -> {
                    val payload = args?.getOrNull(0) as? String ?: ""
                    if (payload.contains("\"Page.reload\"")) {
                        // Fast synchronous Page.loadEventFired arrives BEFORE Page.reload's reply and BEFORE awaitLoad().
                        listener.onMessage(ws, """{"method":"Page.loadEventFired","params":{}}""")
                        val id = Regex("\"id\":(\\d+)").find(payload)?.groupValues?.get(1)?.toInt() ?: 1
                        listener.onMessage(ws, """{"id":$id,"result":{}}""")
                    }
                    true
                }
                "close" -> true
                "cancel" -> Unit
                else -> null
            }
        } as WebSocket

        val host = CdpHost(ws, listener)
        withTimeout(2_000) {
            host.reload()
            host.awaitLoad()
        }
    }

    @Test
    fun audit17_disconnectCompletesAwaitLoadWaiterInsteadOfHanging() = runBlocking {
        val listener = CdpHost.Listener()
        val ws = fakeWebSocket()
        val host = CdpHost(ws, listener)

        val failure = CompletableDeferred<Throwable>()
        val job = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                host.awaitLoad()
            } catch (t: Throwable) {
                failure.complete(t)
            }
        }

        listener.onClosed(ws, 1006, "socket dropped")
        val err = withTimeout(2_000) { failure.await() }
        job.join()
        assertTrue(err.message.orEmpty().contains("1006"))
    }
}
