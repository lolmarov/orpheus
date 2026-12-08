package com.music.spotui.di

import android.content.Context
import android.view.ViewGroup
import app.myspoti.host.android.HiddenPageHost
import app.myspoti.host.android.Logbook
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.InnerTube
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmAccount
import app.myspoti.ytmusic.YtmLibrary
import app.myspoti.ytmusic.YtmMetadata
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Manages the YouTube Music WebView session (`music.youtube.com` + `SAPISID` cookies via
 * [HiddenPageHost] and [YtmAccount]) and persists authentication state across app restarts.
 */
object YtmSessionManager {
    private const val PROFILE = "ytmusic"
    private const val PREFS_NAME = "ytm_session"
    private const val KEY_SIGNED_IN = "signed_in"
    private const val KEY_USER_NAME = "user_name"

    @Volatile private var made = false
    private var appContext: Context? = null
    private var window: WeakReference<ViewGroup>? = null

    val host: HiddenPageHost by lazy {
        made = true
        HiddenPageHost(Graph.app, PROFILE, Ytm.ORIGIN, Ytm.SESSION_URLS, null)
    }

    internal fun countryForLocale(locale: Locale = Locale.getDefault()): String =
        InnerTube.sanitizeCountry(locale.country)

    val account: YtmAccount by lazy {
        YtmAccount(
            host = host,
            cookies = host,
            http = MyspotiRuntime.apiHttp,
            scope = MyspotiRuntime.scope,
            language = { Locale.getDefault().language.ifBlank { "en" } },
            country = { countryForLocale() },
        ).also { a -> a.bridge.logger = { line -> Logbook.log("ytmusic $line") } }
    }

    val api: InnerTube get() = account.api
    val library: YtmLibrary get() = account.library
    val metadata: YtmMetadata get() = account.metadata

    private val _signedIn = MutableStateFlow(false)
    val signedIn: StateFlow<Boolean> = _signedIn

    private val _userName = MutableStateFlow<String?>(null)
    val userName: StateFlow<String?> = _userName

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Restores persisted YouTube Music login state synchronously and verifies the live `SAPISID`
     * cookie in the WebView store asynchronously.
     */
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val p = prefs(app)
        val cachedSignedIn = p.getBoolean(KEY_SIGNED_IN, false)
        val cachedUser = p.getString(KEY_USER_NAME, null)?.takeIf { it.isNotBlank() }
        _signedIn.value = cachedSignedIn
        _userName.value = if (cachedSignedIn) cachedUser else null
        MyspotiRuntime.scope.launch { verifySession() }
    }

    /** Called when the WebView sign-in flow completes on `music.youtube.com`. */
    fun onSignInFinished(ok: Boolean) {
        Logbook.log("ytmusic: sign-in ${if (ok) "done" else "left signed out"}")
        host.flush()
        if (ok) {
            _signedIn.value = true
            appContext?.let { prefs(it).edit().putBoolean(KEY_SIGNED_IN, true).apply() }
            window?.get()?.let(host::attach)
        }
        MyspotiRuntime.scope.launch { verifySession() }
    }

    /** Refreshes the live cookie session (`SAPISID`) and resolves the account name when signed in. */
    suspend fun refreshSession(): Boolean = verifySession()

    private suspend fun verifySession(): Boolean {
        val ok = runCatching { account.refreshSignIn() }.getOrDefault(false)
        _signedIn.value = ok
        Logbook.log("ytmusic: ${if (ok) "signed in" else "not signed in"}")
        if (ok) {
            appContext?.let { prefs(it).edit().putBoolean(KEY_SIGNED_IN, true).apply() }
            window?.get()?.let(host::attach)
            if (_userName.value.isNullOrBlank()) {
                val resolved = runCatching { api.accountName() }.getOrNull()?.takeIf { it.isNotBlank() }
                if (resolved != null) {
                    _userName.value = resolved
                    appContext?.let { prefs(it).edit().putString(KEY_USER_NAME, resolved).apply() }
                }
            }
        } else {
            _userName.value = null
            appContext?.let { prefs(it).edit().putBoolean(KEY_SIGNED_IN, false).remove(KEY_USER_NAME).apply() }
        }
        return ok
    }

    /** Signs out of YouTube Music, clearing session cookies and persisted state. */
    fun signOut() {
        _signedIn.value = false
        _userName.value = null
        appContext?.let { prefs(it).edit().putBoolean(KEY_SIGNED_IN, false).remove(KEY_USER_NAME).apply() }
        MyspotiRuntime.scope.launch {
            runCatching { account.signOut() }
            if (made) host.unload()
        }
    }

    /** Attaches the hidden YouTube Music page to the activity root once signed in. */
    fun attach(container: ViewGroup) {
        window = WeakReference(container)
        if (_signedIn.value) host.attach(container)
    }

    fun detach(container: ViewGroup) {
        if (window?.get() === container) window = null
        if (made) host.detach(container)
    }
}
