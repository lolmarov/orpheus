package com.music.spotui.di

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import app.myspoti.host.android.HiddenPageHost
import app.myspoti.host.android.Logbook
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.InnerTube
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmAccount
import app.myspoti.ytmusic.YtmLibrary
import app.myspoti.ytmusic.YtmMetadata
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.ScreenCache
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.ui.screens.ContextViewModel
import com.music.spotui.ui.viewmodel.SearchViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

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

    private val _sessionEpoch = AtomicLong(0L)

    /**
     * Monotonic YTM session epoch incremented on every sign-out, sign-in completion, or detected
     * account switch so in-flight responses from prior sessions are rejected.
     */
    val sessionEpoch: Long get() = _sessionEpoch.get()

    fun isCurrentEpoch(epoch: Long): Boolean = _sessionEpoch.get() == epoch

    internal var refreshSignInProvider: (suspend () -> Boolean)? = null
    internal var accountNameProvider: (suspend () -> String?)? = null
    internal var signOutAction: (suspend () -> Unit)? = null

    internal fun resetHooksForTests() {
        refreshSignInProvider = null
        accountNameProvider = null
        signOutAction = null
    }

    val host: HiddenPageHost by lazy {
        HiddenPageHost(Graph.app, PROFILE, Ytm.ORIGIN, Ytm.SESSION_URLS, null).also { made = true }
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

    private fun runOnMainOrInline(action: () -> Unit) {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper == null || Looper.myLooper() == mainLooper) {
            action()
        } else {
            Handler(mainLooper).post(action)
        }
    }

    /** Removes all `ytmusic:*` keys from [SongPlayer.library] while keeping Spotify keys intact. */
    internal fun clearYtmLibraryEntries(
        libraryMap: MutableMap<String, Boolean> = SongPlayer.library,
    ) {
        runOnMainOrInline {
            val ytmKeys = libraryMap.keys.filter { it.startsWith("ytmusic:") }
            ytmKeys.forEach { libraryMap.remove(it) }
        }
    }

    /**
     * Writes a `ytmusic:*` liked flag into [SongPlayer.library] only when [expectedEpoch] matches
     * the current YTM session epoch and YTM is signed in, dropping late responses from prior sessions.
     */
    internal fun markYtmTrackLikedIfCurrent(
        expectedEpoch: Long,
        uri: String,
        liked: Boolean,
        libraryMap: MutableMap<String, Boolean> = SongPlayer.library,
    ): Boolean {
        if (!uri.startsWith("ytmusic:") || !isCurrentEpoch(expectedEpoch) || !_signedIn.value) return false
        runOnMainOrInline {
            if (isCurrentEpoch(expectedEpoch) && _signedIn.value) {
                libraryMap[uri] = liked
            }
        }
        return isCurrentEpoch(expectedEpoch) && _signedIn.value
    }

    internal fun markYtmTracksLikedIfCurrent(
        expectedEpoch: Long,
        uris: List<String>,
        liked: Boolean = true,
        libraryMap: MutableMap<String, Boolean> = SongPlayer.library,
    ): Boolean {
        if (uris.isEmpty() || !isCurrentEpoch(expectedEpoch) || !_signedIn.value) return false
        runOnMainOrInline {
            if (isCurrentEpoch(expectedEpoch) && _signedIn.value) {
                uris.forEach { uri ->
                    if (uri.startsWith("ytmusic:")) libraryMap[uri] = liked
                }
            }
        }
        return isCurrentEpoch(expectedEpoch) && _signedIn.value
    }

    private fun clearYtmCachesAndState() {
        clearYtmLibraryEntries()
        DualHomeRepository.invalidateYtm()
        SearchViewModel.clearYtmCache()
        ContextViewModel.clearYtmCache()
        Api.HomeCache.clearYtm()
        ScreenCache.clearYtm()
    }

    /**
     * Restores persisted YouTube Music login state synchronously and verifies the live `SAPISID`
     * cookie in the WebView store asynchronously.
     */
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val epoch = _sessionEpoch.incrementAndGet()
        val p = prefs(app)
        val cachedSignedIn = p.getBoolean(KEY_SIGNED_IN, false)
        val cachedUser = p.getString(KEY_USER_NAME, null)?.takeIf { it.isNotBlank() }
        _signedIn.value = cachedSignedIn
        _userName.value = if (cachedSignedIn) cachedUser else null
        AccountRepository.onYtmStateChanged(cachedSignedIn, if (cachedSignedIn) cachedUser else null)
        MyspotiRuntime.scope.launch { verifySession(epoch = epoch, forceResolveUser = false) }
    }

    /** Called when the WebView sign-in flow completes on `music.youtube.com`. */
    fun onSignInFinished(ok: Boolean) {
        Logbook.log("ytmusic: sign-in ${if (ok) "done" else "left signed out"}")
        if (made || Graph.isInitialized) {
            runCatching { host.flush() }
        }
        val epoch = _sessionEpoch.incrementAndGet()
        clearYtmCachesAndState()
        _userName.value = null
        AccountRepository.onYtmStateChanged(false, null)
        if (ok) {
            _signedIn.value = true
            appContext?.let {
                prefs(it).edit().putBoolean(KEY_SIGNED_IN, true).remove(KEY_USER_NAME).apply()
            }
            AccountRepository.onYtmStateChanged(true, null)
            window?.get()?.let(host::attach)
        } else {
            _signedIn.value = false
            appContext?.let {
                prefs(it).edit().putBoolean(KEY_SIGNED_IN, false).remove(KEY_USER_NAME).apply()
            }
        }
        MyspotiRuntime.scope.launch { verifySession(epoch = epoch, forceResolveUser = ok) }
    }

    /** Refreshes the live cookie session (`SAPISID`) and resolves the account name when signed in. */
    suspend fun refreshSession(): Boolean =
        verifySession(epoch = _sessionEpoch.get(), forceResolveUser = true)

    private suspend fun verifySession(epoch: Long, forceResolveUser: Boolean = false): Boolean {
        val ok = runCatching {
            refreshSignInProvider?.invoke() ?: account.refreshSignIn()
        }.getOrDefault(false)
        if (!isCurrentEpoch(epoch)) return false
        Logbook.log("ytmusic: ${if (ok) "signed in" else "not signed in"}")
        if (ok) {
            _signedIn.value = true
            appContext?.let { prefs(it).edit().putBoolean(KEY_SIGNED_IN, true).apply() }
            window?.get()?.let(host::attach)
            if (forceResolveUser || _userName.value.isNullOrBlank()) {
                val resolved = runCatching {
                    accountNameProvider?.invoke() ?: api.accountName()
                }.getOrNull()?.takeIf { it.isNotBlank() }
                if (!isCurrentEpoch(epoch)) return false
                if (resolved != null) {
                    val previousUser = _userName.value
                    if (!previousUser.isNullOrBlank() && previousUser != resolved) {
                        _sessionEpoch.incrementAndGet()
                        clearYtmCachesAndState()
                        AccountRepository.onYtmStateChanged(false, null)
                    }
                    _userName.value = resolved
                    appContext?.let { prefs(it).edit().putString(KEY_USER_NAME, resolved).apply() }
                    AccountRepository.onYtmStateChanged(true, resolved)
                } else {
                    AccountRepository.onYtmStateChanged(true, _userName.value)
                }
            } else {
                AccountRepository.onYtmStateChanged(true, _userName.value)
            }
        } else {
            val hadSession = _signedIn.value || !_userName.value.isNullOrBlank()
            if (hadSession) {
                _sessionEpoch.incrementAndGet()
            }
            _signedIn.value = false
            _userName.value = null
            appContext?.let { prefs(it).edit().putBoolean(KEY_SIGNED_IN, false).remove(KEY_USER_NAME).apply() }
            AccountRepository.onYtmStateChanged(false, null)
            if (hadSession) {
                clearYtmCachesAndState()
            }
        }
        return ok
    }

    /** Signs out of YouTube Music, clearing session cookies, YTM caches, and persisted state. */
    fun signOut() {
        _sessionEpoch.incrementAndGet()
        _signedIn.value = false
        _userName.value = null
        appContext?.let { prefs(it).edit().putBoolean(KEY_SIGNED_IN, false).remove(KEY_USER_NAME).apply() }
        AccountRepository.onYtmStateChanged(false, null)
        clearYtmCachesAndState()
        MyspotiRuntime.scope.launch {
            val customSignOut = signOutAction
            if (customSignOut != null) {
                runCatching { customSignOut() }
            } else if (made || Graph.isInitialized) {
                runCatching { account.signOut() }
                if (made) runCatching { host.unload() }
            }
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
