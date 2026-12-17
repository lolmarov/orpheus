package com.music.spotui.data.repository

import android.content.Context
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.di.YtmSessionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Snapshot of authentication state for both supported music services.
 */
data class AccountStatus(
    val spotifyConnected: Boolean = false,
    val ytmConnected: Boolean = false,
    val spotifyUser: String? = null,
    val ytmUser: String? = null,
    val spotifyAccountId: String? = null,
    val ytmAccountKey: String? = null,
) {
    val hasAnyAccount: Boolean get() = spotifyConnected || ytmConnected
}

/**
 * Pure reactive state container for [AccountStatus], kept separate from Android singletons so
 * transitions and restart restoration can be unit-tested on the JVM.
 */
class AccountStateStore(initial: AccountStatus = AccountStatus()) {
    private val _status = MutableStateFlow(initial)
    val status: StateFlow<AccountStatus> = _status

    fun reset(next: AccountStatus) {
        _status.value = next
    }

    fun setSpotify(connected: Boolean, user: String? = null, accountId: String? = null) {
        val current = _status.value
        val nextUser = if (connected) user?.takeIf { it.isNotBlank() } ?: current.spotifyUser else null
        val nextId = if (connected) accountId?.takeIf { it.isNotBlank() } ?: current.spotifyAccountId else null
        _status.value = current.copy(
            spotifyConnected = connected,
            spotifyUser = nextUser,
            spotifyAccountId = nextId,
        )
    }

    fun setSpotifyUser(user: String?, accountId: String? = null) {
        val current = _status.value
        if (!current.spotifyConnected) return
        val cleanUser = user?.takeIf { it.isNotBlank() } ?: current.spotifyUser
        val cleanId = accountId?.takeIf { it.isNotBlank() } ?: current.spotifyAccountId
        if (cleanUser == current.spotifyUser && cleanId == current.spotifyAccountId) return
        _status.value = current.copy(spotifyUser = cleanUser, spotifyAccountId = cleanId)
    }

    fun setYtm(connected: Boolean, user: String? = null, accountKey: String? = null) {
        val current = _status.value
        val nextUser = if (connected) user?.takeIf { it.isNotBlank() } ?: current.ytmUser else null
        val nextKey = if (connected) accountKey?.takeIf { it.isNotBlank() } ?: current.ytmAccountKey else null
        _status.value = current.copy(
            ytmConnected = connected,
            ytmUser = nextUser,
            ytmAccountKey = nextKey,
        )
    }
}

/**
 * Unified repository tracking authentication status for both Spotify and YouTube Music.
 * Persists and restores state across app restarts and updates reactively on login/logout.
 */
object AccountRepository {
    private const val SPOTIFY_PREFS = "myspoti_prefs"
    private const val KEY_SPOTIFY_LOGGED_IN = "LoggedIn"
    private const val KEY_SPOTIFY_USER = "CurrentAccountName"

    private val store = AccountStateStore()
    val status: StateFlow<AccountStatus> = store.status

    @Volatile private var observing = false

    fun init(context: Context) {
        val app = context.applicationContext
        val spotifyPrefs = app.getSharedPreferences(SPOTIFY_PREFS, Context.MODE_PRIVATE)
        val spotifyLoggedIn = spotifyPrefs.getBoolean(KEY_SPOTIFY_LOGGED_IN, false)
        val cachedSpotifyUser = ProfileCache.name?.takeIf { it.isNotBlank() }
            ?: spotifyPrefs.getString(KEY_SPOTIFY_USER, null)?.takeIf { it.isNotBlank() }
            ?: runCatching { MyspotiRuntime.host.accounts.list.value.current?.name }.getOrNull()?.takeIf { it.isNotBlank() }

        val cachedSpotifyId = runCatching { MyspotiRuntime.host.accounts.list.value.current?.key }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: ProfileCache.id?.takeIf { it.isNotBlank() }

        val ytmSignedIn = YtmSessionManager.signedIn.value
        val ytmUser = YtmSessionManager.userName.value
        val ytmAccountKey = YtmSessionManager.accountKey.value?.takeIf { it.isNotBlank() }

        store.reset(
            AccountStatus(
                spotifyConnected = spotifyLoggedIn,
                ytmConnected = ytmSignedIn,
                spotifyUser = if (spotifyLoggedIn) cachedSpotifyUser else null,
                ytmUser = if (ytmSignedIn) ytmUser else null,
                spotifyAccountId = if (spotifyLoggedIn) cachedSpotifyId else null,
                ytmAccountKey = if (ytmSignedIn) ytmAccountKey else null,
            ),
        )

        if (observing || !MyspotiRuntime.isStarted) return
        observing = true
        MyspotiRuntime.scope.launch {
            launch {
                combine(
                    YtmSessionManager.signedIn,
                    YtmSessionManager.userName,
                    YtmSessionManager.accountKey,
                ) { ok, user, key -> Triple(ok, user, key) }
                    .collect { (ok, user, key) -> store.setYtm(ok, user, key) }
            }
            launch {
                MyspotiRuntime.host.accounts.list.collect { list ->
                    val current = list.current
                    if (store.status.value.spotifyConnected) {
                        store.setSpotifyUser(current?.name, current?.key ?: ProfileCache.id)
                    }
                }
            }
        }
    }

    fun onSpotifyConnected(user: String? = null, accountId: String? = null) {
        val resolved = user?.takeIf { it.isNotBlank() }
            ?: ProfileCache.name?.takeIf { it.isNotBlank() }
            ?: runCatching { MyspotiRuntime.host.accounts.list.value.current?.name }.getOrNull()?.takeIf { it.isNotBlank() }
        val resolvedId = accountId?.takeIf { it.isNotBlank() }
            ?: runCatching { MyspotiRuntime.host.accounts.list.value.current?.key }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: ProfileCache.id?.takeIf { it.isNotBlank() }
        store.setSpotify(true, resolved, resolvedId)
    }

    fun onSpotifyUserResolved(user: String?, accountId: String? = null) {
        val resolvedId = accountId?.takeIf { it.isNotBlank() }
            ?: ProfileCache.id?.takeIf { it.isNotBlank() }
            ?: runCatching { MyspotiRuntime.host.accounts.list.value.current?.key }.getOrNull()?.takeIf { it.isNotBlank() }
        store.setSpotifyUser(user, resolvedId)
    }

    fun onSpotifyDisconnected() {
        store.setSpotify(false, null, null)
        HubLibraryStore.clearOnSignOut(spotify = true, ytm = false)
    }

    fun onYtmStateChanged(connected: Boolean, user: String? = null, accountKey: String? = null) {
        if (!connected) {
            store.setYtm(false, null, null)
            HubLibraryStore.clearOnSignOut(spotify = false, ytm = true)
        } else {
            val resolvedKey = accountKey?.takeIf { it.isNotBlank() }
                ?: runCatching { YtmSessionManager.accountKey.value }.getOrNull()?.takeIf { it.isNotBlank() }
            store.setYtm(true, user, resolvedKey)
        }
    }
}
