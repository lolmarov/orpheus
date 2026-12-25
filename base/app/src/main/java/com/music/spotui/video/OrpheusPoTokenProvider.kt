/* SPDX-License-Identifier: GPL-3.0-only
 * Adapted from TeamNewPipe/NewPipe PoTokenWebView.kt and PoTokenProviderImpl.kt
 * using pure Kotlin coroutines and OkHttp (no RxJava).
 */
package com.music.spotui.video

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import app.myspoti.host.android.Logbook
import com.music.spotui.di.Graph
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("SetJavaScriptEnabled")
class OrpheusPoTokenWebView private constructor(
    context: Context,
    private val readyDeferred: CompletableDeferred<OrpheusPoTokenWebView>,
) : Closeable {
    private val webView = WebView(context.applicationContext)
    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seq = AtomicInteger(0)
    private val pendingMints = ConcurrentHashMap<String, CompletableDeferred<String>>()

    @Volatile private var expirationEpochMs: Long = 0L

    init {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.userAgentString = USER_AGENT
        settings.blockNetworkLoads = true
        webView.addJavascriptInterface(this, JS_INTERFACE)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.message().contains("Uncaught")) {
                    failInit(PoTokenException("BadWebView: ${m.message()}"))
                }
                return super.onConsoleMessage(m)
            }
        }
    }

    private fun start(context: Context) {
        scope.launch {
            val html = try {
                context.applicationContext.assets.open("po_token.html").bufferedReader().use { it.readText() }
            } catch (t: Throwable) {
                failInit(PoTokenException("po_token.html load failed", t))
                return@launch
            }
            val hooked = html.replaceFirst(
                "</script>",
                "\n$JS_INTERFACE.downloadAndRunBotguard()</script>",
            )
            runOnMain {
                if (!closed.get()) {
                    webView.loadDataWithBaseURL("https://www.youtube.com", hooked, "text/html", "utf-8", null)
                }
            }
        }
    }

    @JavascriptInterface
    fun downloadAndRunBotguard() {
        if (closed.get()) return
        scope.launch {
            try {
                val body = postBotguard(
                    url = "https://www.youtube.com/api/jnn/v1/Create",
                    payload = """["$REQUEST_KEY"]""",
                )
                val challengeJson = PoTokenCodec.parseChallengeData(body)
                runOnMain {
                    if (closed.get()) return@runOnMain
                    webView.evaluateJavascript(
                        """try {
                            var data = $challengeJson;
                            runBotGuard(data).then(function (result) {
                                window.webPoSignalOutput = result.webPoSignalOutput;
                                $JS_INTERFACE.onRunBotguardResult(result.botguardResponse);
                            }, function (error) {
                                $JS_INTERFACE.onJsInitializationError(String(error));
                            });
                        } catch (error) {
                            $JS_INTERFACE.onJsInitializationError(String(error));
                        }""",
                        null,
                    )
                }
            } catch (t: Throwable) {
                failInit(PoTokenException("Create failed: ${t.javaClass.simpleName}", t))
            }
        }
    }

    @JavascriptInterface
    fun onRunBotguardResult(botguardResponse: String) {
        if (closed.get()) return
        scope.launch {
            try {
                val body = postBotguard(
                    url = "https://www.youtube.com/api/jnn/v1/GenerateIT",
                    payload = """["$REQUEST_KEY","$botguardResponse"]""",
                )
                val (integrityU8, expirationSec) = PoTokenCodec.parseIntegrityTokenData(body)
                val ttlSec = (expirationSec - 600L).coerceAtLeast(60L)
                expirationEpochMs = System.currentTimeMillis() + ttlSec * 1000L
                runOnMain {
                    if (closed.get()) return@runOnMain
                    webView.evaluateJavascript("window.integrityToken = $integrityU8;") {
                        if (!closed.get()) readyDeferred.complete(this@OrpheusPoTokenWebView)
                    }
                }
            } catch (t: Throwable) {
                failInit(PoTokenException("GenerateIT failed: ${t.javaClass.simpleName}", t))
            }
        }
    }

    @JavascriptInterface
    fun onJsInitializationError(error: String) {
        failInit(PoTokenException("JS init error: ${error.take(120)}"))
    }

    @JavascriptInterface
    fun onObtainPoTokenResult(reqId: String, poTokenU8: String) {
        val waiter = pendingMints.remove(reqId) ?: return
        try {
            waiter.complete(PoTokenCodec.u8ToBase64(poTokenU8))
        } catch (t: Throwable) {
            waiter.completeExceptionally(t)
        }
    }

    @JavascriptInterface
    fun onObtainPoTokenError(reqId: String, error: String) {
        pendingMints.remove(reqId)?.completeExceptionally(PoTokenException(error.take(120)))
    }

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        closed.get() || expirationEpochMs <= nowMs

    suspend fun mint(identifier: String, timeoutMs: Long = 8_000L): String {
        if (closed.get()) throw PoTokenException("PoTokenWebView closed")
        val reqId = seq.incrementAndGet().toString()
        val waiter = CompletableDeferred<String>()
        pendingMints[reqId] = waiter
        val u8Id = PoTokenCodec.stringToU8(identifier)
        runOnMain {
            if (closed.get()) {
                pendingMints.remove(reqId)?.completeExceptionally(PoTokenException("PoTokenWebView closed"))
                return@runOnMain
            }
            webView.evaluateJavascript(
                """try {
                    var poTokenU8 = obtainPoToken(window.webPoSignalOutput, window.integrityToken, $u8Id);
                    var poTokenU8String = "";
                    for (var i = 0; i < poTokenU8.length; i++) {
                        if (i !== 0) poTokenU8String += ",";
                        poTokenU8String += poTokenU8[i];
                    }
                    $JS_INTERFACE.onObtainPoTokenResult("$reqId", poTokenU8String);
                } catch (error) {
                    $JS_INTERFACE.onObtainPoTokenError("$reqId", String(error));
                }""",
                null,
            )
        }
        return try {
            withTimeout(timeoutMs) { waiter.await() }
        } finally {
            pendingMints.remove(reqId)
        }
    }

    private fun postBotguard(url: String, payload: String): String {
        val req = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_PROTOBUF))
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json+protobuf")
            .header("x-goog-api-key", GOOGLE_API_KEY)
            .header("x-user-agent", "grpc-web-javascript/0.1")
            .build()
        YouTubeSource.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw PoTokenException("HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    private fun failInit(err: Throwable) {
        if (readyDeferred.completeExceptionally(err)) {
            close()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val pending = pendingMints.values.toList()
        pendingMints.clear()
        pending.forEach { it.completeExceptionally(PoTokenException("PoTokenWebView closed")) }
        runOnMain {
            // Never call clearCache(true): it wipes the shared WebView cache for Spotify/YTM.
            runCatching { webView.clearHistory() }
            runCatching { webView.loadUrl("about:blank") }
            runCatching { webView.onPause() }
            runCatching { webView.removeAllViews() }
            runCatching { webView.destroy() }
        }
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val JS_INTERFACE = "PoTokenWebView"
        private val JSON_PROTOBUF = "application/json+protobuf".toMediaType()
        private val mainHandler = Handler(Looper.getMainLooper())

        private fun runOnMain(block: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) block()
            else mainHandler.post(block)
        }

        suspend fun create(context: Context, timeoutMs: Long = 12_000L): OrpheusPoTokenWebView {
            val ready = CompletableDeferred<OrpheusPoTokenWebView>()
            val created = CompletableDeferred<OrpheusPoTokenWebView>()
            runOnMain {
                try {
                    val instance = OrpheusPoTokenWebView(context, ready)
                    created.complete(instance)
                    instance.start(context)
                } catch (t: Throwable) {
                    val ex = PoTokenException("WebView init failed: ${t.javaClass.simpleName}", t)
                    created.completeExceptionally(ex)
                    ready.completeExceptionally(ex)
                }
            }
            val instance = created.await()
            return try {
                withTimeout(timeoutMs) { ready.await() }
            } catch (t: Throwable) {
                instance.close()
                throw t
            }
        }
    }
}

/**
 * Single-flight on-device BotGuard Proof-of-Origin (`poToken`) provider for both
 * authenticated `WEB_REMIX` playback and NewPipeExtractor's `YoutubeStreamExtractor`.
 * Never logs actual token values.
 */
object OrpheusPoTokenProvider : PoTokenProvider {
    data class AuthPoTokens(val playerPoToken: String, val streamingPoToken: String)

    private data class CachedPot(val result: PoTokenResult, val expiresAtMs: Long)
    private data class CachedSessionPot(val streamingPot: String, val expiresAtMs: Long)

    private const val POT_CACHE_TTL_MS = 20 * 60_000L
    private const val MAX_POT_CACHE_ENTRIES = 64

    private val lock = Any()
    private val potCache = ConcurrentHashMap<String, CachedPot>()
    private val sessionPotCache = ConcurrentHashMap<String, CachedSessionPot>()
    @Volatile private var badWebView = false
    @Volatile private var disabledUntilMs = 0L

    fun invalidate() {
        synchronized(lock) {
            potCache.clear()
            sessionPotCache.clear()
        }
    }

    /** Mints `(playerPoToken, streamingPoToken)` for a signed-in YTM session identifier + `videoId`. */
    fun getAuthenticatedPoTokens(sessionIdentifier: String, videoId: String): AuthPoTokens? {
        val sid = sessionIdentifier.trim()
        if (sid.isEmpty() || videoId.isBlank() || badWebView || !Graph.isInitialized) return null
        if (SystemClock.elapsedRealtime() < disabledUntilMs) return null
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return try {
            mintPair(sid, videoId, isAuth = true, forceRecreate = false)
                .let { AuthPoTokens(it.playerRequestPoToken.orEmpty(), it.streamingDataPoToken.orEmpty()) }
                .takeIf { it.playerPoToken.isNotBlank() && it.streamingPoToken.isNotBlank() }
        } catch (t: Throwable) {
            Logbook.log("potoken: auth err=${t.javaClass.simpleName} msg=${t.message?.take(60).orEmpty()}")
            null
        }
    }

    override fun getWebClientPoToken(videoId: String): PoTokenResult? {
        if (badWebView || !Graph.isInitialized) return null
        if (SystemClock.elapsedRealtime() < disabledUntilMs) return null
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return try {
            val visitor = fetchAnonVisitorData() ?: return null
            mintPair(visitor, videoId, isAuth = false, forceRecreate = false)
        } catch (t: Throwable) {
            Logbook.log("potoken: web err=${t.javaClass.simpleName} msg=${t.message?.take(60).orEmpty()}")
            null
        }
    }

    override fun getWebEmbedClientPoToken(videoId: String): PoTokenResult? = null
    override fun getAndroidClientPoToken(videoId: String): PoTokenResult? = null
    override fun getIosClientPoToken(videoId: String): PoTokenResult? = null

    private fun mintPair(
        sessionId: String,
        videoId: String,
        isAuth: Boolean,
        forceRecreate: Boolean,
    ): PoTokenResult {
        val cacheKey = "$isAuth|$sessionId|$videoId"
        val now = SystemClock.elapsedRealtime()
        if (!forceRecreate) {
            potCache[cacheKey]?.takeIf { now < it.expiresAtMs }?.let { return it.result }
        }
        return synchronized(lock) {
            val lockedNow = SystemClock.elapsedRealtime()
            if (!forceRecreate) {
                potCache[cacheKey]?.takeIf { lockedNow < it.expiresAtMs }?.let { return@synchronized it.result }
            }
            val t0 = lockedNow
            val result = try {
                runBlocking {
                    // Strictly ephemeral: always destroy the temporary BotGuard WebView immediately after minting.
                    val gen = OrpheusPoTokenWebView.create(Graph.app, timeoutMs = 12_000L)
                    try {
                        val sessionKey = "$isAuth|$sessionId"
                        val cachedStreaming = if (!forceRecreate) {
                            sessionPotCache[sessionKey]?.takeIf { lockedNow < it.expiresAtMs }?.streamingPot
                        } else null
                        // BotGuard requirement: mint the session/GVS token first before any video token.
                        val streamingPot = cachedStreaming ?: gen.mint(sessionId, timeoutMs = 8_000L).also {
                            sessionPotCache[sessionKey] = CachedSessionPot(it, SystemClock.elapsedRealtime() + POT_CACHE_TTL_MS)
                        }
                        val playerPot = gen.mint(videoId, timeoutMs = 8_000L)
                        PoTokenResult(sessionId, playerPot, streamingPot)
                    } finally {
                        runCatching { gen.close() }
                    }
                }
            } catch (t: Throwable) {
                if (t.message?.contains("BadWebView") == true) {
                    badWebView = true
                } else {
                    disabledUntilMs = SystemClock.elapsedRealtime() + 2 * 60_000L
                }
                Logbook.log("potoken: init err=${t.javaClass.simpleName} ms=${SystemClock.elapsedRealtime() - t0}")
                throw t
            }
            Logbook.log("potoken: minted ephemeral auth=$isAuth ms=${SystemClock.elapsedRealtime() - t0}")
            if (potCache.size >= MAX_POT_CACHE_ENTRIES) {
                potCache.entries.removeIf { SystemClock.elapsedRealtime() >= it.value.expiresAtMs }
                if (potCache.size >= MAX_POT_CACHE_ENTRIES) potCache.clear()
            }
            potCache[cacheKey] = CachedPot(result, SystemClock.elapsedRealtime() + POT_CACHE_TTL_MS)
            result
        }
    }

    private fun fetchAnonVisitorData(): String? = runCatching {
        val info = InnertubeClientRequestInfo.ofWebClient()
        info.clientInfo.clientVersion = YoutubeParsingHelper.getClientVersion()
        val loc = Locale.getDefault()
        val gl = app.myspoti.ytmusic.InnerTube.sanitizeCountry(loc.country)
        YoutubeParsingHelper.getVisitorDataFromInnertube(
            info,
            Localization("en", gl),
            ContentCountry(gl),
            YoutubeParsingHelper.getYouTubeHeaders(),
            YoutubeParsingHelper.YOUTUBEI_V1_URL,
            null,
            false,
        )?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
