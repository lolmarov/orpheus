/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.web.PageBridge
import app.myspoti.web.PageHost
import app.myspoti.web.SessionCookies
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * YouTube Music as the user's account provider, on one hidden page ([host], with [cookies], the
 * session the user signed in to in a WebView of the official site): the page and its script, the
 * web app's API on that session, the library read and the metadata.
 */
class YtmAccount(
    val host: PageHost,
    private val cookies: SessionCookies,
    http: OkHttpClient,
    scope: CoroutineScope,
    language: () -> String = { "en" },
    country: () -> String = { "US" },
    diagnostics: (String) -> Unit = {},
) {
    val bridge = PageBridge(host, YtmPage.SCRIPT, scope)
    val page = YtmPage(bridge)
    val bootstrap = YtmBootstrapHttp(http = http, cookies = { cookies.header(Ytm.ORIGIN) })
    val api = InnerTube(
        http, cookies = { cookies.header(Ytm.ORIGIN) },
        clientVersion = { bootstrap.current?.clientVersion ?: page.pageInfo("clientVersion") ?: InnerTube.DEFAULT_CLIENT_VERSION },
        language = { bootstrap.current?.hl ?: page.pageInfo("hl") ?: language() },
        country = {
            val rawGl = bootstrap.current?.gl ?: page.pageInfo("gl")
            val pageGl = rawGl?.trim()?.uppercase()?.takeIf { it.length == 2 && it != "RU" }
            pageGl ?: InnerTube.sanitizeCountry(country())
        },
        authUser = { bootstrap.current?.authUser ?: page.authUser ?: "0" },
        pageId = { bootstrap.current?.delegatedSessionId ?: page.delegatedSessionId },
        visitorData = { bootstrap.current?.visitorData ?: page.visitorData },
        signatureTimestamp = { bootstrap.current?.signatureTimestamp ?: page.signatureTimestamp },
        youtubeCookies = { cookies.header("https://www.youtube.com") ?: cookies.header(Ytm.ORIGIN) },
    )
    val library = YtmLibrary(api, diagnostics = diagnostics)
    val metadata = YtmMetadata(api)

    val effectiveAuthUser: String? get() = bootstrap.current?.authUser ?: page.authUser
    val effectiveSignatureTimestamp: Long? get() = bootstrap.current?.signatureTimestamp ?: page.signatureTimestamp
    val poTokenSessionIdentifier: String? get() = bootstrap.current?.poTokenSessionIdentifier ?: page.poTokenSessionIdentifier

    suspend fun refreshBootstrap(force: Boolean = false): YtmBootstrapConfig? = bootstrap.getOrFetch(force)

    fun invalidateBootstrap() {
        bootstrap.invalidate()
        api.clearTrackingCache()
    }

    private val openedForSession = AtomicBoolean(false)

    private val _signedIn = MutableStateFlow(false)
    /** The session holds a signed-in account (its auth cookie), as last read ([refreshSignIn]). */
    val signedIn: StateFlow<Boolean> = _signedIn

    private val _generation = AtomicLong(0L)
    /** Monotonic session generation bumped on sign-out to reject stale in-flight auth checks. */
    val generation: Long get() = _generation.get()

    /** Reads the session's cookies again: true when an account is signed in. */
    suspend fun refreshSignIn(): Boolean {
        val gen = _generation.get()
        val ok = Ytm.signedIn(cookies.header(Ytm.ORIGIN))
        if (_generation.get() != gen) return false
        _signedIn.value = ok
        return ok
    }

    /** Loads the web app's home in the hidden page (nothing plays there). */
    suspend fun open() {
        openedForSession.set(true)
        host.navigate(Ytm.HOME_URL)
    }

    /** Idempotently opens the hidden page once per session so `ytm-page.js` populates live metadata. */
    suspend fun ensureOpen() {
        if (openedForSession.compareAndSet(false, true)) {
            try {
                host.navigate(Ytm.HOME_URL)
            } catch (t: Throwable) {
                openedForSession.set(false)
                throw t
            }
        }
    }

    /** Resets the per-session page-open latch so account switches reload the hidden YTM page. */
    fun resetPageOpen() {
        openedForSession.set(false)
    }

    /** Signs out: the session's cookies are deleted and bootstrap metadata cleared. */
    suspend fun signOut() {
        _generation.incrementAndGet()
        val hadOpenPage = openedForSession.getAndSet(false)
        _signedIn.value = false
        invalidateBootstrap()
        bridge.clearInfo()
        cookies.clear()
        if (hadOpenPage) {
            host.navigate(Ytm.HOME_URL)
        }
    }
}
