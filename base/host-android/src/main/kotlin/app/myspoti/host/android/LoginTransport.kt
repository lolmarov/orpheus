package app.myspoti.host.android

import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CompressionInterceptor
import okhttp3.Gzip
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.brotli.Brotli
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Sends Spotify's sign-in `fetch` POST requests (`/login/code/send`, `/login/code/verify`,
 * `/login/password`, `/api/login`) through the platform Chromium stack ([PlatformStack] on
 * Android 14+, [CronetStack] / OkHttp on older Android) instead of the WebView's own network
 * stack, stripping WebView's forced `X-Requested-With: <package>` header while preserving
 * cookies in [CookieManager].
 */
internal class LoginTransport(
    private val view: WebView,
    private val fingerprint: Fingerprint,
    private val cookieJar: () -> CookieManager,
) {
    fun install() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) {
            Logbook.log("login transport: unavailable (missing WebView feature)")
            return
        }
        WebViewCompat.addWebMessageListener(view, "MyspotiLoginNet", setOf(ORIGIN)) { _, message, origin, mainFrame, _ ->
            if (mainFrame && origin.toString() == ORIGIN) message.data?.let(::receive)
        }
        WebViewCompat.addDocumentStartJavaScript(view, SCRIPT, setOf(ORIGIN))
        Logbook.log("login transport installed")
    }

    private fun receive(raw: String) {
        val m = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val url = m.optString("url")
        val method = m.optString("method")
        val body = m.optString("body")
        if (!allowed(method, url) || body.length > MAX_BODY_CHARS) return
        val id = m.optInt("id", -1).takeIf { it >= 0 } ?: return
        val doc = m.optString("doc")
        val given = m.optJSONObject("headers") ?: JSONObject()

        val ua = view.settings.userAgentString
        val referer = view.url?.takeIf { it.startsWith("$ORIGIN/") } ?: "$ORIGIN/"
        val acceptLanguage = Fingerprint.acceptLanguage(android.os.LocaleList.getDefault().toLanguageTags().split(','))
        val brands = m.optString("brands").ifBlank { fingerprint.secChUa }
        val cookie = cookieJar().getCookie(url)
        val headers = buildHeaders(given, ua, referer, acceptLanguage, brands, cookie)
        val path = runCatching { URI(url).path }.getOrNull() ?: "/login"

        val useProxy = usesProxy(url)
        if (!useProxy && Build.VERSION.SDK_INT >= 34) {
            PlatformStack.fetch(view.context.applicationContext, url, "POST", headers, body) { code, respHeaders, text, _, err ->
                val ct = respHeaders.lastOrNull { it.first.equals("content-type", true) }?.second.orEmpty()
                val cookies = respHeaders.filter { it.first.equals("set-cookie", true) }.map { it.second }
                finish(id, doc, path, "http_engine", code, ct, text, cookies, err)
            }
            return
        }
        if (!useProxy && CronetStack.available) {
            CronetStack.fetch(url, "POST", headers, body) { code, respHeaders, text, _, err ->
                val ct = respHeaders.lastOrNull { it.first.equals("content-type", true) }?.second.orEmpty()
                val cookies = respHeaders.filter { it.first.equals("set-cookie", true) }.map { it.second }
                finish(id, doc, path, "cronet", code, ct, text, cookies, err)
            }
            return
        }
        val mediaType = (headers["Content-Type"] ?: "application/json").toMediaType()
        val request = Request.Builder().url(url).headers(headers).post(body.toRequestBody(mediaType)).build()
        http.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) =
                finish(id, doc, path, "okhttp", 0, "", "", emptyList(), e.message ?: "failed")

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val text = runCatching { r.body.string() }.getOrElse { "" }
                    val ct = r.header("Content-Type").orEmpty()
                    finish(id, doc, path, "okhttp", r.code, ct, text, r.headers.values("set-cookie"), null)
                }
            }
        })
    }

    private fun finish(
        id: Int,
        doc: String,
        path: String,
        stack: String,
        status: Int,
        contentType: String,
        body: String,
        setCookies: List<String>,
        error: String?,
    ) {
        view.post {
            if (setCookies.isNotEmpty()) {
                val jar = cookieJar()
                setCookies.forEach { jar.setCookie(ORIGIN, it) }
                jar.flush()
            }
            Logbook.log(
                "login transport $path -> $status (stack=$stack, cookies=${setCookies.size}" +
                    if (error != null) ", err=$error)" else ")",
            )
            if (status >= 400 && body.isNotBlank()) {
                Logbook.log("login transport $path error body=${body.replace(Regex("\\s+"), " ").take(200)}")
            }
            val ct = contentType.substringBefore(';').trim().ifBlank { "application/json" }
            val reply = JSONObject()
                .put("id", id)
                .put("doc", doc)
                .put("status", status)
                .put("ct", ct)
                .put("body", body)
                .toString()
                .replace("\u2028", "\\u2028")
                .replace("\u2029", "\\u2029")
            view.evaluateJavascript("window.__mspLoginReply && window.__mspLoginReply($reply)", null)
        }
    }

    companion object {
        private const val ORIGIN = "https://accounts.spotify.com"
        private const val MAX_BODY_CHARS = 65_536
        private val ALLOWED_PATHS = setOf(
            "/login/code/send",
            "/login/code/verify",
            "/login/password",
            "/api/login",
        )
        private val MANAGED_HEADERS = setOf(
            "cookie",
            "host",
            "content-length",
            "x-requested-with",
            "user-agent",
            "origin",
            "referer",
            "accept-encoding",
            "accept-language",
            "sec-ch-ua",
            "sec-ch-ua-mobile",
            "sec-ch-ua-platform",
            "sec-fetch-site",
            "sec-fetch-mode",
            "sec-fetch-dest",
        )

        private val http: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .proxySelector(ProxyGate.selector())
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .followRedirects(false)
                .addInterceptor(CompressionInterceptor(Brotli, Gzip))
                .build()
        }

        fun resetConnections() = http.connectionPool.evictAll()

        /**
         * Returns true when [selector] routes [url] through a non-direct proxy.
         * PlatformStack/CronetStack cannot use ProxyGate's ProxySelector, so proxied requests
         * must go through OkHttp to honor ProxyGate consistently.
         */
        internal fun usesProxy(
            url: String,
            selector: java.net.ProxySelector = ProxyGate.selector(),
        ): Boolean = runCatching {
            selector.select(URI(url)).any { it.type() != java.net.Proxy.Type.DIRECT }
        }.getOrDefault(false)

        fun allowed(method: String, url: String): Boolean = runCatching {
            val u = URI(url)
            method.equals("POST", ignoreCase = true) &&
                u.scheme == "https" &&
                u.host == "accounts.spotify.com" &&
                u.port in listOf(-1, 443) &&
                u.userInfo == null &&
                u.path in ALLOWED_PATHS
        }.getOrDefault(false)

        internal fun buildHeaders(
            given: JSONObject,
            userAgent: String,
            referer: String,
            acceptLanguage: String,
            brands: String,
            cookie: String?,
        ): Headers {
            val builder = Headers.Builder()
            var hasContentType = false
            var hasAccept = false
            val keys = given.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val lower = key.lowercase()
                if (lower in MANAGED_HEADERS) continue
                val value = given.optString(key)
                if (value.isNotBlank()) {
                    if (lower == "content-type") hasContentType = true
                    if (lower == "accept") hasAccept = true
                    builder.set(key, value)
                }
            }
            if (!hasContentType) builder.set("Content-Type", "application/json")
            if (!hasAccept) builder.set("Accept", "application/json, text/plain, */*")
            builder.set("User-Agent", userAgent)
            builder.set("Origin", ORIGIN)
            builder.set("Referer", referer)
            if (acceptLanguage.isNotBlank()) builder.set("Accept-Language", acceptLanguage)
            builder.set("Sec-Fetch-Site", "same-origin")
            builder.set("Sec-Fetch-Mode", "cors")
            builder.set("Sec-Fetch-Dest", "empty")
            if (brands.isNotBlank()) builder.set("sec-ch-ua", brands)
            builder.set("sec-ch-ua-mobile", "?1")
            builder.set("sec-ch-ua-platform", "\"Android\"")
            if (!cookie.isNullOrBlank()) builder.set("Cookie", cookie)
            return builder.build()
        }

        private val SCRIPT = """
            (() => {
              if (window !== window.top || window.__mspLoginReply || !window.MyspotiLoginNet) return;
              const original = window.fetch.bind(window), pending = new Map();
              const doc = Math.random().toString(36).slice(2); let seq = 0;
              const paths = new Set(['/login/code/send', '/login/code/verify', '/login/password', '/api/login']);
              window.__mspLoginReply = r => {
                if (!r || r.doc !== doc) return;
                const p = pending.get(r.id); if (!p) return;
                clearTimeout(p.timer); pending.delete(r.id);
                if (!r.status) p.reject(new TypeError('Login network request failed'));
                else p.resolve(new Response(r.body, { status: r.status, headers: { 'content-type': r.ct || 'application/json' } }));
              };
              window.fetch = async (input, init) => {
                let req, u;
                try {
                  req = new Request(input, init);
                  u = new URL(req.url);
                } catch (e) {
                  return original(input, init);
                }
                if (u.origin !== '$ORIGIN' || req.method.toUpperCase() !== 'POST' || !paths.has(u.pathname)) {
                  return original(input, init);
                }
                const body = await req.clone().text();
                if (body.length > $MAX_BODY_CHARS) throw new TypeError('Login request too large');
                const headers = Object.fromEntries(req.headers.entries());
                const brands = (navigator.userAgentData && navigator.userAgentData.brands || [])
                  .map(b => '"' + b.brand + '";v="' + b.version + '"').join(', ');
                return new Promise((resolve, reject) => {
                  const id = ++seq;
                  const timer = setTimeout(() => { pending.delete(id); reject(new TypeError('Login request timed out')); }, 28000);
                  pending.set(id, { resolve, reject, timer });
                  window.MyspotiLoginNet.postMessage(JSON.stringify({ id, doc, url: req.url, method: 'POST', headers, brands, body }));
                });
              };
            })();
        """.trimIndent()
    }
}
