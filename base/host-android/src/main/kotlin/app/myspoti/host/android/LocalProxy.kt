package app.myspoti.host.android

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/**
 * A proxy the app runs itself, on `127.0.0.1`, so that both the WebView and the app's own HTTP
 * stack can go out through SOCKS5 or an HTTP proxy without taking the phone's one VPN slot.
 *
 * Why a bridge and not the proxy directly:
 *  - **Credentials.** Chromium's proxy override (`ProxyConfig`) has no place for a user name or a
 *    password, and SOCKS5 authentication is not supported at all. Here the upstream may ask for
 *    both: this side answers, the page never sees a proxy login.
 *  - **Bypass.** A song's file comes from a music service that is not blocked; sending it through
 *    a distant tunnel would only make the download slower. Hosts in [ProxySettings.bypass] are
 *    connected to directly, everything else goes upstream.
 *
 * Only `CONNECT` is served (every URL the app and the page use is `https`); anything else is
 * answered `501`, which is honest — a client that wants a plain `http://` fetch will fall back to
 * a direct connection or fail visibly, not silently leak through.
 */
internal class LocalProxy(private val settings: ProxySettings) {

    private var server: ServerSocket? = null
    private val worker = AtomicInteger(0)

    /** Where clients point: `127.0.0.1:<port>`. Null while the bridge is not running. */
    @Volatile var port: Int = 0
        private set

    val running: Boolean get() = server?.isClosed == false && port > 0

    /** Binds the bridge to a free loopback port and starts accepting. Returns the port. */
    @Synchronized
    fun start(): Int {
        stop()
        val socket = ServerSocket(0, BACKLOG, java.net.InetAddress.getByName("127.0.0.1"))
        socket.soTimeout = ACCEPT_TIMEOUT_MS
        server = socket
        port = socket.localPort
        Thread({ acceptLoop(socket) }, "local-proxy-$port").apply {
            isDaemon = true
            start()
        }
        Logbook.log("proxy: bridge on 127.0.0.1:$port, upstream ${settings.describe()}")
        return port
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        port = 0
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                break
            }
            // Many connections at once is normal (the page opens a dozen for its own assets).
            if (worker.get() > MAX_CONNECTIONS) {
                runCatching { client.close() }
                continue
            }
            worker.incrementAndGet()
            Thread({ serve(client) }, "local-proxy-conn").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = IO_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()
            val head = readHead(input) ?: return
            val firstLine = head.lineSequence().firstOrNull().orEmpty()
            val parts = firstLine.split(' ')
            if (parts.size < 2 || !parts[0].equals("CONNECT", true)) {
                respond(output, "501 Not Implemented")
                return
            }
            val hostPort = parts[1]
            val host = hostPort.substringBeforeLast(':', hostPort)
            val targetPort = hostPort.substringAfterLast(':', "443").toIntOrNull() ?: 443

            val upstream = try {
                if (settings.bypasses(host)) direct(host, targetPort) else throughProxy(host, targetPort)
            } catch (e: Exception) {
                Logbook.log("proxy: $host:$targetPort failed: ${e.javaClass.simpleName}: ${e.message}")
                respond(output, "502 Bad Gateway")
                return
            }
            output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            output.flush()
            pump(client, input, output, upstream)
        } catch (_: Exception) {
            // A client that went away mid-connection is not an error worth a log line.
        } finally {
            runCatching { client.close() }
            worker.decrementAndGet()
        }
    }

    /** Straight to the host: a service that is not blocked does not need the tunnel. */
    private fun direct(host: String, port: Int): Socket =
        Socket().apply {
            connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            soTimeout = IO_TIMEOUT_MS
        }

    private fun throughProxy(host: String, port: Int): Socket = when (settings.type) {
        ProxySettings.Type.SOCKS5 -> socks5(host, port)
        ProxySettings.Type.HTTP -> httpProxy(host, port)
    }

    /** SOCKS5 (RFC 1928) with optional user name and password (RFC 1929). */
    private fun socks5(host: String, port: Int): Socket {
        val socket = Socket().apply {
            connect(InetSocketAddress(settings.host, settings.port), CONNECT_TIMEOUT_MS)
            soTimeout = IO_TIMEOUT_MS
        }
        val inp = socket.getInputStream()
        val out = socket.getOutputStream()
        val user = settings.user
        val pass = settings.password

        // Greeting: no authentication, and user name/password when both are given.
        if (user.isNotEmpty() || pass.isNotEmpty()) {
            out.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
        } else {
            out.write(byteArrayOf(0x05, 0x01, 0x00))
        }
        out.flush()
        val version = readByte(inp)
        if (version != 0x05) throw IOException("socks5: not a SOCKS5 proxy (reply $version)")
        when (val method = readByte(inp)) {
            0x00 -> Unit
            0x02 -> {
                val u = user.toByteArray()
                val p = pass.toByteArray()
                val auth = ByteArray(3 + u.size + p.size)
                auth[0] = 0x01
                auth[1] = u.size.toByte()
                u.copyInto(auth, 2)
                auth[2 + u.size] = p.size.toByte()
                p.copyInto(auth, 3 + u.size)
                out.write(auth)
                out.flush()
                val ok = readByte(inp) == 0x01 && readByte(inp) == 0x00
                if (!ok) throw IOException("socks5: the proxy refused these credentials")
            }
            0xFF -> throw IOException("socks5: the proxy accepts none of the offered methods")
            else -> throw IOException("socks5: unexpected method $method")
        }

        // CONNECT by name, not by address: the name is resolved at the proxy, which is the point.
        val name = host.toByteArray(Charsets.UTF_8)
        val req = ByteArray(7 + name.size)
        req[0] = 0x05
        req[1] = 0x01
        req[2] = 0x00
        req[3] = 0x03
        req[4] = name.size.toByte()
        name.copyInto(req, 5)
        req[5 + name.size] = ((port shr 8) and 0xff).toByte()
        req[6 + name.size] = (port and 0xff).toByte()
        out.write(req)
        out.flush()

        if (readByte(inp) != 0x05) throw IOException("socks5: bad reply version")
        val code = readByte(inp)
        if (code != 0x00) throw IOException("socks5: refused, code $code")
        readByte(inp) // reserved
        when (val atyp = readByte(inp)) {
            0x01 -> skip(inp, 4 + 2)
            0x04 -> skip(inp, 16 + 2)
            0x03 -> skip(inp, readByte(inp) + 2)
            else -> throw IOException("socks5: unknown address type $atyp")
        }
        return socket
    }

    /** HTTP proxy: `CONNECT` with Basic credentials when a user name is set. */
    private fun httpProxy(host: String, port: Int): Socket {
        val socket = Socket().apply {
            connect(InetSocketAddress(settings.host, settings.port), CONNECT_TIMEOUT_MS)
            soTimeout = IO_TIMEOUT_MS
        }
        val auth = if (settings.user.isEmpty() && settings.password.isEmpty()) {
            ""
        } else {
            val token = Base64.getEncoder().encodeToString("${settings.user}:${settings.password}".toByteArray())
            "Proxy-Authorization: Basic $token\r\n"
        }
        val request = "CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n$auth\r\n"
        socket.getOutputStream().apply {
            write(request.toByteArray(Charsets.ISO_8859_1))
            flush()
        }
        val reply = readHead(BufferedInputStream(socket.getInputStream()))
            ?: throw IOException("http proxy: no reply")
        val status = reply.lineSequence().firstOrNull().orEmpty().split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        if (status !in 200..299) throw IOException("http proxy: refused with $status")
        return socket
    }

    private fun readByte(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw IOException("proxy: connection closed")
        return b
    }

    private fun skip(input: InputStream, count: Int) {
        repeat(count) { readByte(input) }
    }

    private fun respond(out: OutputStream, status: String) {
        runCatching {
            out.write("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".toByteArray())
            out.flush()
        }
    }

    /** Reads headers up to the empty line (`\r\n\r\n`), bounded: a proxy client sends little. */
    private fun readHead(input: InputStream): String? {
        val bytes = java.io.ByteArrayOutputStream(512)
        var matched = 0
        while (bytes.size() < MAX_HEAD) {
            val b = input.read()
            if (b < 0) return null
            bytes.write(b)
            matched = when {
                matched == 0 && b == 13 -> 1
                matched == 1 && b == 10 -> 2
                matched == 2 && b == 13 -> 3
                matched == 3 && b == 10 -> return bytes.toString("ISO-8859-1")
                b == 13 -> 1
                else -> 0
            }
        }
        return null
    }

    companion object {
        private const val BACKLOG = 64
        private const val MAX_CONNECTIONS = 128
        private const val MAX_HEAD = 8192
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val IO_TIMEOUT_MS = 120_000
        private const val ACCEPT_TIMEOUT_MS = 2_000

        /** Copies both ways, half-closing each output on EOF so responses finish after client half-close. */
        internal fun pump(client: Socket, clientIn: InputStream, clientOut: OutputStream, upstream: Socket) {
            try {
                val upIn = upstream.getInputStream()
                val upOut = upstream.getOutputStream()
                val tower = Thread {
                    val ok = runCatching { copy(upIn, clientOut) }.isSuccess
                    if (ok) {
                        runCatching { client.shutdownOutput() }
                    } else {
                        runCatching { upstream.close() }
                        runCatching { client.close() }
                    }
                }.apply { isDaemon = true; start() }
                val clientOk = runCatching {
                    val buffer = ByteArray(16 * 1024)
                    while (!upstream.isClosed && !client.isClosed) {
                        val n = try {
                            clientIn.read(buffer)
                        } catch (_: java.net.SocketTimeoutException) {
                            if (tower.isAlive) continue else break
                        }
                        if (n <= 0) break
                        upOut.write(buffer, 0, n)
                        upOut.flush()
                    }
                }.isSuccess
                if (clientOk) {
                    runCatching { upstream.shutdownOutput() }
                } else {
                    runCatching { upstream.close() }
                }
                runCatching { tower.join() }
            } finally {
                runCatching { upstream.close() }
            }
        }

        private fun copy(from: InputStream, to: OutputStream) {
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = from.read(buffer)
                if (n <= 0) break
                to.write(buffer, 0, n)
                to.flush()
            }
        }
    }
}
