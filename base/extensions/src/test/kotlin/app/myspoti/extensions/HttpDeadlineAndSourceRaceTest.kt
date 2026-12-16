package app.myspoti.extensions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.reflect.KClass

class HttpDeadlineAndSourceRaceTest {

    @Test
    fun basicHttpHonorsSubSecondDeadlineAndBindsCallTimeoutToOneX() {
        val observedCallTimeoutMs = AtomicLong(-1L)
        val observedReadTimeoutMs = AtomicLong(-1L)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            observedCallTimeoutMs.set(chain.call().timeout().timeoutNanos() / 1_000_000L)
            observedReadTimeoutMs.set(chain.readTimeoutMillis().toLong())
            entered.countDown()
            release.await(2, TimeUnit.SECONDS)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("ok".toResponseBody())
                .build()
        }.build()

        val t0 = System.nanoTime()
        try {
            BasicHttp.send(HttpRequest("https://example.org/slow", timeout = 150), "test-ua", client)
            fail("Expected sub-second timeout")
        } catch (_: IOException) {
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("Expected interceptor to run", entered.await(1, TimeUnit.SECONDS))
            assertEquals(150L, observedCallTimeoutMs.get())
            assertEquals(150L, observedReadTimeoutMs.get())
            assertTrue("Sub-second deadline took $elapsedMs ms (expected < 600 ms)", elapsedMs < 600L)
        } finally {
            release.countDown()
            client.dispatcher.executorService.shutdownNow()
        }
    }

    @Test
    fun basicHttpCancelsUnderlyingCallOnCoroutineCancellation() = runBlocking {
        val enqueued = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val cancelCount = AtomicInteger(0)
        val isCanceledFlag = AtomicBoolean(false)
        val req = Request.Builder().url("https://example.org/cancel").build()

        val call = object : Call {
            private val tags = mutableMapOf<Class<*>, Any>()
            @Volatile private var cb: Callback? = null
            override fun request(): Request = req
            override fun enqueue(responseCallback: Callback) {
                cb = responseCallback
                enqueued.countDown()
            }
            override fun execute(): Response = error("unexpected execute")
            override fun cancel() {
                cancelCount.incrementAndGet()
                isCanceledFlag.set(true)
                cancelled.countDown()
                cb?.onFailure(this, IOException("cancelled"))
            }
            override fun isExecuted(): Boolean = enqueued.count == 0L
            override fun isCanceled(): Boolean = isCanceledFlag.get()
            override fun timeout(): Timeout = Timeout()
            override fun clone(): Call = this
            override fun addEventListener(eventListener: EventListener) = Unit
            override fun <T : Any> tag(type: KClass<T>): T? = tag(type.java)
            override fun <T> tag(type: Class<out T>): T? = synchronized(tags) { type.cast(tags[type]) }
            override fun <T : Any> tag(type: KClass<T>, computeIfAbsent: () -> T): T = tag(type.java, computeIfAbsent)
            override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T = synchronized(tags) {
                type.cast(tags[type]) ?: computeIfAbsent().also { tags[type] = it }
            }
        }

        val job = launch(Dispatchers.IO) {
            try {
                runInterruptible { BasicHttp.executeCall(call, 5_000L) }
                fail("Expected cancellation")
            } catch (_: CancellationException) {
                // Expected when coroutine cancels
            } catch (_: InterruptedIOException) {
                // Also acceptable if thrown before CancellationException conversion
            }
        }

        assertTrue(enqueued.await(2, TimeUnit.SECONDS))
        job.cancel()
        job.join()
        assertTrue(cancelled.await(2, TimeUnit.SECONDS))
        assertTrue(cancelCount.get() >= 1)
    }

    @Test
    fun extensionRuntimePropagatesSubSecondRemainingDeadlineToHostHttp() {
        val observedTimeout = AtomicInteger(-1)
        val manifest = Manifest(
            id = "io.test.deadline",
            name = "Deadline",
            version = "1",
            author = "Test",
            provides = listOf("audio-source"),
            permissions = listOf(PermissionRequest("audio.source"), PermissionRequest("network", listOf("example.org"))),
        )
        val host = object : Host {
            val store = MemoryStorage()
            override fun storage(extensionId: String) = store
            override fun setting(extensionId: String, key: String): String? = null
            override fun log(extensionId: String, message: String) = Unit
            override fun http(extensionId: String, request: HttpRequest): HttpResponse {
                observedTimeout.set(request.timeout)
                return HttpResponse(200, emptyMap(), """{"url":"https://example.org/a.mp3"}""")
            }
        }
        val script = """
            myspoti.provide('audio-source', function() {
                var r = myspoti.http.get('https://example.org/api');
                return JSON.parse(r.body);
            });
        """
        ExtensionRuntime(manifest, script, host, manifest.asks().map { it.key }.toSet()).use { rt ->
            rt.start()
            val out = rt.call(Hook.AUDIO_SOURCE, "{}", 450)
            assertNotNull(out)
            assertTrue(
                "Expected sub-second remaining timeout in 1..450, got ${observedTimeout.get()}",
                observedTimeout.get() in 1..450,
            )
        }
    }

    @Test
    fun sourceRaceKeepsMixedLosslessAndLossyFallbackResultsForLosslessQuality() {
        val manifest = Manifest(
            id = "io.test.gap_u5",
            name = "GapU5",
            version = "1",
            author = "Test",
            provides = listOf("download-source"),
            permissions = listOf(PermissionRequest("download.source"), PermissionRequest("network", listOf("example.org"))),
        )
        val host = object : Host {
            val store = MemoryStorage()
            override fun storage(extensionId: String) = store
            override fun setting(extensionId: String, key: String): String? = null
            override fun log(extensionId: String, message: String) = Unit
            override fun http(extensionId: String, request: HttpRequest): HttpResponse = HttpResponse(200, emptyMap(), "{}")
        }
        val script = """
            myspoti.provide('download-source', function(t) {
                if (!t.source) return myspoti.sources.race('download-source', t, ['lossyOnly', 'mixed']);
                if (t.source === 'lossyOnly') {
                    return [{ url: 'https://example.org/only.mp3', format: 'mp3', provider: 'Lossy' }];
                }
                return [
                    { url: 'https://example.org/track.flac', format: 'flac', provider: 'Monochrome', isrcMatched: true },
                    { url: 'https://example.org/fallback.m4a', format: 'm4a', provider: 'YouTube Music' }
                ];
            });
        """
        ExtensionRuntime(manifest, script, host, manifest.asks().map { it.key }.toSet()).use { rt ->
            rt.start()
            val out = rt.call(Hook.DOWNLOAD_SOURCE, """{"quality":"hi-res"}""", 5_000)
            assertNotNull("Mixed lossless+lossy lane must not be discarded", out)
            val files = DownloadFile.parseList(out!!)
            assertEquals(2, files.size)
            assertTrue(files[0].lossless)
            assertEquals("Monochrome", files[0].provider)
            assertEquals("YouTube Music", files[1].provider)
        }
    }
}
