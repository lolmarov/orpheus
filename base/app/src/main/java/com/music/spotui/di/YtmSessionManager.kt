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
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.ui.screens.ContextViewModel
import com.music.spotui.ui.viewmodel.SearchViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.security.MessageDigest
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
    // 0.5.5 stored a hash of the mutable display name in account_key.
    // Never use it to open a parked profile, even when the name still matches.
    private const val KEY_ACCOUNT_KEY = "verified_channel_key"
    private const val LEGACY_ACCOUNT_KEY = "account_key"
    private const val KEY_SHARED_HISTORY_SPLIT = "shared_history_split"
    private const val KEY_AUTH_USER = "auth_user"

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
    internal var accountKeyProvider: (suspend () -> String?)? = null
    internal var authUserProvider: (() -> String?)? = null
    internal var signOutAction: (suspend () -> Unit)? = null
    internal var libraryForTests: YtmLibrary? = null

    internal fun resetHooksForTests() {
        refreshSignInProvider = null
        accountNameProvider = null
        accountKeyProvider = null
        authUserProvider = null
        signOutAction = null
        libraryForTests = null
    }

    internal fun stableAccountKey(rawId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(rawId.trim().toByteArray(Charsets.UTF_8))
        // Legacy keys were "ytm_" + hash(displayName). The name may itself look like a UC id.
        return "ytm_channel_" + digest.take(12).joinToString("") { "%02x".format(it) }
    }

    val host: HiddenPageHost by lazy {
        HiddenPageHost(Graph.app, PROFILE, Ytm.ORIGIN, Ytm.SESSION_URLS, null).also { made = true }
    }

    internal fun countryForLocale(locale: Locale = Locale.getDefault()): String =
        InnerTube.sanitizeCountry(locale.country)

    private val accountLazy = lazy {
        YtmAccount(
            host = host,
            cookies = host,
            http = MyspotiRuntime.apiHttp,
            scope = MyspotiRuntime.scope,
            language = { Locale.getDefault().language.ifBlank { "en" } },
            country = { countryForLocale() },
            diagnostics = { line -> Logbook.log(line) },
        ).also { a ->
            a.bridge.logger = { line -> Logbook.log("ytmusic $line") }
            MyspotiRuntime.scope.launch {
                a.bridge.info.collect { info ->
                    if (info != null && _signedIn.value) {
                        a.page.authUser?.let { updateAuthUser(it) }
                    }
                }
            }
        }
    }

    val account: YtmAccount by accountLazy

    internal fun isAccountInitializedForTests(): Boolean = accountLazy.isInitialized()

    val api: InnerTube get() = account.api
    val library: YtmLibrary get() = account.library
    val metadata: YtmMetadata get() = account.metadata

    private val _signedIn = MutableStateFlow(false)
    val signedIn: StateFlow<Boolean> = _signedIn

    private val _userName = MutableStateFlow<String?>(null)
    val userName: StateFlow<String?> = _userName

    private val _accountKey = MutableStateFlow<String?>(null)
    val accountKey: StateFlow<String?> = _accountKey

    private val _authUser = MutableStateFlow("0")
    /** Active Google account index (`SESSION_INDEX`) sanitized to a short non-negative integer. */
    val authUser: StateFlow<String> = _authUser

    internal fun updateAuthUser(raw: String?, persist: Boolean = true) {
        val sanitized = InnerTube.sanitizeAuthUser(raw)
        _authUser.value = sanitized
        if (persist) {
            appContext?.let { prefs(it).edit().putString(KEY_AUTH_USER, sanitized).apply() }
        }
    }

    private fun readPageAuthUser(): String? =
        authUserProvider?.invoke()?.let(InnerTube::sanitizeAuthUser)
            ?: if (accountLazy.isInitialized()) account.effectiveAuthUser else null

    internal fun resetSessionFields() {
        _signedIn.value = false
        _userName.value = null
        _accountKey.value = null
        _authUser.value = "0"
        appContext?.let {
            prefs(it).edit()
                .putBoolean(KEY_SIGNED_IN, false)
                .remove(KEY_USER_NAME)
                .remove(KEY_ACCOUNT_KEY)
                .remove(KEY_AUTH_USER)
                .apply()
        }
    }

    private fun refreshAuthUserFromPage(resetIfAbsent: Boolean = false) {
        val pageIndex = readPageAuthUser()
        when {
            pageIndex != null -> updateAuthUser(pageIndex)
            resetIfAbsent -> {
                _authUser.value = "0"
                appContext?.let { prefs(it).edit().remove(KEY_AUTH_USER).apply() }
            }
        }
    }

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
        if (accountLazy.isInitialized()) {
            account.library.invalidateCursors()
        }
        libraryForTests?.invalidateCursors()
        DualHomeRepository.invalidateYtm()
        SearchViewModel.clearYtmCache()
        ContextViewModel.clearYtmCache()
        Api.HomeCache.clearYtm()
        ScreenCache.clearYtm()
        runCatching { com.music.spotui.video.YouTubeSource.clearAccountCaches() }
        runCatching { com.music.spotui.video.OrpheusPoTokenProvider.invalidate() }
        runCatching { YtmAudioResolver.forgetAll() }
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
        val cachedAccountKey = p.getString(KEY_ACCOUNT_KEY, null)?.takeIf { it.startsWith("ytm_channel_") }
        val cachedAuthUser = InnerTube.sanitizeAuthUser(p.getString(KEY_AUTH_USER, "0"))
        val legacyKey = p.getString(LEGACY_ACCOUNT_KEY, null)
        _signedIn.value = cachedSignedIn
        _userName.value = if (cachedSignedIn) cachedUser else null
        _accountKey.value = if (cachedSignedIn) cachedAccountKey else null
        _authUser.value = if (cachedSignedIn) cachedAuthUser else "0"
        when {
            !cachedSignedIn -> {
                // Older installs mixed YTM with Spotify. Avoid parsing the whole ledger on every start.
                val migrate = !p.getBoolean(KEY_SHARED_HISTORY_SPLIT, false)
                ListenHistory.parkYtm(null, extractShared = migrate)
                if (migrate) p.edit().putBoolean(KEY_SHARED_HISTORY_SPLIT, true).apply()
            }
            cachedAccountKey != null -> ListenHistory.claimYtm(cachedAccountKey)
            else -> ListenHistory.prepareUnverifiedYtmSession(legacyKey)
        }
        if (legacyKey != null) p.edit().remove(LEGACY_ACCOUNT_KEY).apply()
        AccountRepository.onYtmStateChanged(cachedSignedIn, if (cachedSignedIn) cachedUser else null)
        MyspotiRuntime.scope.launch { verifySession(epoch = epoch, forceResolveUser = false) }
    }

    /** Called when the WebView sign-in flow completes on `music.youtube.com`. */
    fun onSignInFinished(ok: Boolean) {
        Logbook.log("ytmusic: sign-in ${if (ok) "done" else "left signed out"}")
        if (made || Graph.isInitialized) {
            runCatching { host.flush() }
        }
        SongPlayer.flushListenSession()
        val epoch = _sessionEpoch.incrementAndGet()
        YtmHistorySync.reset()
        if (accountLazy.isInitialized()) account.invalidateBootstrap()
        val previousKey = _accountKey.value
        ListenHistory.parkYtm(previousKey)
        clearYtmCachesAndState()
        _userName.value = null
        _accountKey.value = null
        _authUser.value = "0"
        AccountRepository.onYtmStateChanged(false, null)
        if (ok) {
            _signedIn.value = true
            appContext?.let {
                prefs(it).edit()
                    .putBoolean(KEY_SIGNED_IN, true)
                    .remove(KEY_USER_NAME)
                    .remove(KEY_ACCOUNT_KEY)
                    .remove(KEY_AUTH_USER)
                    .apply()
            }
            AccountRepository.onYtmStateChanged(true, null)
        } else {
            _signedIn.value = false
            appContext?.let {
                prefs(it).edit()
                    .putBoolean(KEY_SIGNED_IN, false)
                    .remove(KEY_USER_NAME)
                    .remove(KEY_ACCOUNT_KEY)
                    .remove(KEY_AUTH_USER)
                    .apply()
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
            val hasTestProviders = refreshSignInProvider != null || accountKeyProvider != null || accountNameProvider != null
            if (!hasTestProviders && (Graph.isInitialized || accountLazy.isInitialized())) {
                val needBootstrap = forceResolveUser || !accountLazy.isInitialized() || account.bootstrap.current == null
                if (needBootstrap) {
                    runCatching { account.refreshBootstrap(force = forceResolveUser) }
                        .getOrNull()?.authUser?.let { updateAuthUser(it) }
                }
            }
            refreshAuthUserFromPage()
            val needsIdentity = forceResolveUser || _accountKey.value == null || _userName.value.isNullOrBlank()
            val profile = if (needsIdentity) {
                try {
                    if (accountKeyProvider != null || accountNameProvider != null) {
                        InnerTube.AccountIdentity(accountNameProvider?.invoke(), accountKeyProvider?.invoke())
                    } else {
                        api.accountIdentity()
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null // Offline refresh keeps only a previously verified ID for this session.
                }
            } else null
            if (!isCurrentEpoch(epoch)) return false
            val previousKey = _accountKey.value
            val resolvedName = profile?.name?.takeIf { it.isNotBlank() }
            val effectiveKey = profile?.channelId?.takeIf { it.isNotBlank() }?.let(::stableAccountKey)
                ?: previousKey

            if (previousKey != null && effectiveKey != null && previousKey != effectiveKey) {
                SongPlayer.flushListenSession()
                _sessionEpoch.incrementAndGet()
                YtmHistorySync.reset()
                if (accountLazy.isInitialized()) account.invalidateBootstrap()
                ListenHistory.parkYtm(previousKey)
                _userName.value = null
                appContext?.let { prefs(it).edit().remove(KEY_USER_NAME).apply() }
                refreshAuthUserFromPage(resetIfAbsent = true)
                clearYtmCachesAndState()
                AccountRepository.onYtmStateChanged(false, null)
                if (!hasTestProviders && (Graph.isInitialized || accountLazy.isInitialized())) {
                    runCatching { account.refreshBootstrap(force = true) }
                        .getOrNull()?.authUser?.let { updateAuthUser(it) }
                }
            }

            if (effectiveKey != null && effectiveKey != previousKey) {
                ListenHistory.claimYtm(effectiveKey)
                _accountKey.value = effectiveKey
                appContext?.let { prefs(it).edit().putString(KEY_ACCOUNT_KEY, effectiveKey).apply() }
            }

            if (resolvedName != null) {
                _userName.value = resolvedName
                appContext?.let { prefs(it).edit().putString(KEY_USER_NAME, resolvedName).apply() }
                AccountRepository.onYtmStateChanged(true, resolvedName)
            } else {
                AccountRepository.onYtmStateChanged(true, _userName.value)
            }
        } else {
            val hadSession = _signedIn.value || !_userName.value.isNullOrBlank() || !_accountKey.value.isNullOrBlank()
            val previousKey = _accountKey.value
            if (hadSession) {
                SongPlayer.flushListenSession()
                _sessionEpoch.incrementAndGet()
                YtmHistorySync.reset()
                ListenHistory.parkYtm(previousKey)
            }
            resetSessionFields()
            AccountRepository.onYtmStateChanged(false, null)
            if (hadSession) {
                clearYtmCachesAndState()
            }
        }
        return ok
    }

    /** Signs out of YouTube Music, clearing session cookies, YTM caches, and persisted state. */
    fun signOut() {
        SongPlayer.flushListenSession()
        _sessionEpoch.incrementAndGet()
        YtmHistorySync.reset()
        if (accountLazy.isInitialized()) account.invalidateBootstrap()
        val previousKey = _accountKey.value
        resetSessionFields()
        AccountRepository.onYtmStateChanged(false, null)
        ListenHistory.parkYtm(previousKey)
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

    /** In-memory player `STS` (signatureTimestamp) reported by YTM HTTP bootstrap (or fallback page), or null if absent. */
    fun pageSignatureTimestamp(): Long? =
        if (accountLazy.isInitialized()) account.effectiveSignatureTimestamp else null

    /** BotGuard session identifier (`delegatedSessionId` / `dataSyncId` / `visitorData`) from HTTP bootstrap. */
    suspend fun poTokenSessionIdentifier(waitReadyMs: Long = 0L): String? {
        if (accountLazy.isInitialized()) {
            account.poTokenSessionIdentifier?.let { return it }
            if (_signedIn.value) {
                return runCatching { account.refreshBootstrap()?.poTokenSessionIdentifier }.getOrNull()
            }
            return null
        }
        return null
    }

    /**
     * Fetches `/youtubei/v1/player` directly using the signed-in session cookies without spawning
     * or waiting on a persistent hidden WebView.
     */
    fun invalidateBootstrap() {
        if (accountLazy.isInitialized()) account.invalidateBootstrap()
    }

    suspend fun fetchAuthenticatedPlayerDirect(
        videoId: String,
        cpn: String,
        sts: Long? = null,
        poToken: String? = null,
        requireDirectUrl: Boolean = false,
        requireVideo: Boolean = false,
    ): kotlinx.serialization.json.JsonObject? {
        if (!_signedIn.value) return null
        return try {
            account.api.fetchAuthenticatedPlayer(
                videoId = videoId,
                cpn = cpn,
                sts = sts,
                poToken = poToken,
                requireDirectUrl = requireDirectUrl,
                requireVideo = requireVideo,
            )
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (t: Throwable) {
            Logbook.log("ytm-auth: direct_err=${t.javaClass.simpleName}")
            null
        }
    }

    /**
     * Deprecated hidden-WebView player fetch (removed in 0.8.0 to eliminate the second permanent
     * Chromium renderer). Always returns `null`; callers use [fetchAuthenticatedPlayerDirect].
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun fetchAuthenticatedPlayer(
        videoId: String,
        cpn: String,
        sts: Long? = null,
        waitReadyMs: Long = 0L,
        poToken: String? = null,
    ): kotlinx.serialization.json.JsonObject? = null

    /** Retained for MainActivity compatibility; YTM no longer mounts a permanent hidden WebView. */
    fun attach(container: ViewGroup) {
        window = WeakReference(container)
    }

    fun detach(container: ViewGroup) {
        if (window?.get() === container) window = null
        if (made) host.detach(container)
    }
}
