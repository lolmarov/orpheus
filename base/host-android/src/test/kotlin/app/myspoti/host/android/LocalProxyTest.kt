package app.myspoti.host.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class LocalProxyTest {

    @Test
    fun gapD9_pumpHalfClosesUpstreamOnClientEofSoDelayedResponseCompletes() {
        ServerSocket(0).use { upstreamServer ->
            ServerSocket(0).use { bridgeServer ->
                val upstreamReceived = AtomicReference("")
                val upstreamSawEof = CountDownLatch(1)

                val upstreamThread = Thread {
                    upstreamServer.accept().use { up ->
                        val body = up.getInputStream().readBytes().toString(Charsets.UTF_8)
                        upstreamReceived.set(body)
                        upstreamSawEof.countDown()
                        // Simulate upstream processing delay after client half-closed its output
                        Thread.sleep(150)
                        up.getOutputStream().apply {
                            write("RESPONSE-AFTER-HALF-CLOSE".toByteArray(Charsets.UTF_8))
                            flush()
                        }
                    }
                }.apply { isDaemon = true; start() }

                val bridgeThread = Thread {
                    bridgeServer.accept().use { bridgeClient ->
                        bridgeClient.soTimeout = 5_000
                        Socket().apply {
                            connect(InetSocketAddress("127.0.0.1", upstreamServer.localPort), 5_000)
                            soTimeout = 5_000
                        }.use { upstream ->
                            LocalProxy.pump(
                                client = bridgeClient,
                                clientIn = BufferedInputStream(bridgeClient.getInputStream()),
                                clientOut = bridgeClient.getOutputStream(),
                                upstream = upstream,
                            )
                        }
                    }
                }.apply { isDaemon = true; start() }

                Socket("127.0.0.1", bridgeServer.localPort).use { client ->
                    client.soTimeout = 5_000
                    client.getOutputStream().apply {
                        write("REQUEST-PAYLOAD".toByteArray(Charsets.UTF_8))
                        flush()
                    }
                    // Client half-closes immediately after sending request; must still receive full response
                    client.shutdownOutput()

                    assertTrue("upstream should observe client EOF via half-close", upstreamSawEof.await(3, TimeUnit.SECONDS))
                    assertEquals("REQUEST-PAYLOAD", upstreamReceived.get())

                    val response = client.getInputStream().readBytes().toString(Charsets.UTF_8)
                    assertEquals("RESPONSE-AFTER-HALF-CLOSE", response)
                }

                upstreamThread.join(3_000)
                bridgeThread.join(3_000)
            }
        }
    }

    @Test
    fun gapD7_usesProxyDetectsActiveProxyRouteVsDirect() {
        val directSelector = object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> = listOf(Proxy.NO_PROXY)
            override fun connectFailed(uri: URI, sa: SocketAddress, ioe: java.io.IOException) = Unit
        }
        val httpProxySelector = object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> =
                listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 18080)))
            override fun connectFailed(uri: URI, sa: SocketAddress, ioe: java.io.IOException) = Unit
        }

        assertFalse(LoginTransport.usesProxy("https://accounts.spotify.com/login/code/send", directSelector))
        assertTrue(LoginTransport.usesProxy("https://accounts.spotify.com/login/code/send", httpProxySelector))
    }
}
