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

    fun setSpotify(connected: Boolean, user: String? = null) {
        val current = _status.value
        val nextUser = if (connected) user?.takeIf { it.isNotBlank() } ?: current.spotifyUser else null
        _status.value = current.copy(spotifyConnected = connected, spotifyUser = nextUser)
    }

    fun setSpotifyUser(user: String?) {
        val current = _status.value
        if (!current.spotifyConnected) return
        val clean = user?.takeIf { it.isNotBlank() } ?: return
        _status.value = current.copy(spotifyUser = clean)
    }

    fun setYtm(connected: Boolean, user: String? = null) {
        val current = _status.value
        val nextUser = if (connected) user?.takeIf { it.isNotBlank() } ?: current.ytmUser else null
        _status.value = current.copy(ytmConnected = connected, ytmUser = nextUser)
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

        val ytmSignedIn = YtmSessionManager.signedIn.value
        val ytmUser = YtmSessionManager.userName.value

        store.reset(
            AccountStatus(
                spotifyConnected = spotifyLoggedIn,
                ytmConnected = ytmSignedIn,
                spotifyUser = if (spotifyLoggedIn) cachedSpotifyUser else null,
                ytmUser = if (ytmSignedIn) ytmUser else null,
            ),
        )

        if (observing || !MyspotiRuntime.isStarted) return
        observing = true
        MyspotiRuntime.scope.launch {
            launch {
                combine(YtmSessionManager.signedIn, YtmSessionManager.userName) { ok, user -> ok to user }
                    .collect { (ok, user) -> store.setYtm(ok, user) }
            }
            launch {
                MyspotiRuntime.host.accounts.list.collect { list ->
                    val name = list.current?.name
                    if (store.status.value.spotifyConnected && !name.isNullOrBlank()) {
                        store.setSpotifyUser(name)
                    }
                }
            }
        }
    }

    fun onSpotifyConnected(user: String? = null) {
        val resolved = user?.takeIf { it.isNotBlank() }
            ?: ProfileCache.name?.takeIf { it.isNotBlank() }
            ?: runCatching { MyspotiRuntime.host.accounts.list.value.current?.name }.getOrNull()?.takeIf { it.isNotBlank() }
        store.setSpotify(true, resolved)
    }

    fun onSpotifyUserResolved(user: String?) {
        store.setSpotifyUser(user)
    }

    fun onSpotifyDisconnected() {
        store.setSpotify(false, null)
    }

    fun onYtmStateChanged(connected: Boolean, user: String? = null) {
        store.setYtm(connected, user)
    }
}
