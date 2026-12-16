package app.myspoti

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import app.myspoti.engine.R
import app.myspoti.host.android.LoginLoad
import app.myspoti.host.android.Logbook
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.SessionWait
import com.music.spotui.App
import com.music.spotui.di.AutoBrowser
import com.music.spotui.ui.screens.WelcomeScreen
import com.music.spotui.ui.theme.SpotuiTheme
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * How long the player page is given to prove the session (a non-anonymous token) once it comes back.
 * The sign-in page stays in front while this runs — the address alone is never taken for a session —
 * and only a real token hands the screen to the player (see [MainActivity.watchLoginReturn]).
 */
private const val SESSION_WAIT_MS = 6_000L

/** The most a returning page may take to get its bridge ready before the wait gives up anyway. */
private const val SESSION_LOAD_MAX_MS = 60_000L

/** What one token check says of the session. */
internal enum class SessionCheck { SIGNED_IN, SIGNED_OUT, UNKNOWN }

/**
 * Reads one [MyspotiRuntime.isSignedIn] answer. Only an answer signs out: an anonymous token, or a
 * Spotify sign-in page open. A check that failed (a bridge error, a token.get left waiting its 20 s,
 * a page offline) says nothing of the session. Taken for "anonymous", it signed the user out with
 * no network and sent them to a sign-in page that could not load either: the reported relogin loop.
 */
internal fun sessionCheck(answer: Result<Boolean>): SessionCheck = answer.fold(
    onSuccess = { if (it) SessionCheck.SIGNED_IN else SessionCheck.SIGNED_OUT },
    // The activity going away is not a failed check: the collect must end there.
    onFailure = { if (it is kotlinx.coroutines.CancellationException) throw it else SessionCheck.UNKNOWN },
)

/**
 * The app's only screen host: the Compose UI, with the Web Player page attached behind it.
 * The page comes to the front only to sign in, on Spotify's own login pages.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var root: FrameLayout
    private var spotifySignedIn by mutableStateOf(false)
    private var enteredApp by mutableStateOf(false)
    private var showingLogin by mutableStateOf(false)
    /** Back from Spotify's login, waiting for the session: a native loading screen, not the web page. */
    private var connecting by mutableStateOf(false)
    /** A pending wait for the session to prove itself after the login page came back. */
    private var loginWait: kotlinx.coroutines.Job? = null
    /** The wait ended with a player that never became ready: an error with Try again, not another spinner. */
    private var loginProblem by mutableStateOf(false)
    /** The one-time setup screen (permissions, battery) after signing in. */
    private var setupNeeded by mutableStateOf(false)
    /** In the picture-in-picture window: only the music video (or, with [pipSong], the song card) is drawn. */
    private var inPip by mutableStateOf(false)
    /** The window holds the song ([com.music.spotui.ui.components.SongPip]), not the music video. */
    private var pipSong by mutableStateOf(false)
    private var pipReceiver: android.content.BroadcastReceiver? = null
    private var pipWatch: kotlinx.coroutines.Job? = null
    private var pendingDeepLink: DeepLinkTarget? = null

    private val prefs get() = getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE)
    /** Android TV: the short TV version of the app (see [com.music.spotui.ui.tv.TvApp]). */
    private val tv by lazy { com.music.spotui.ui.tv.Tv.isTv(this) }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Edge to edge on every Android version (15+ enforces it, 14 and older do not): the pages draw
        // under the status bar and handle its inset, otherwise a band of the window's colour sits
        // above their gradient on 14 and older.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        // The user's rotation choice (portrait by default); changes are applied from the UI below.
        requestedOrientation = orientationFor(resources.configuration)
        val initialAccountStatus = com.music.spotui.data.repository.AccountRepository.status.value
        spotifySignedIn = initialAccountStatus.spotifyConnected
        enteredApp = initialAccountStatus.hasAnyAccount
        setupNeeded = com.music.spotui.ui.screens.Setup.needed(this)
        // A TV has no setup to go through (no battery or file prompts there).
        if (tv) { setupNeeded = false }
        root = FrameLayout(this)
        val compose = ComposeView(this).apply {
            setContent {
                SpotuiTheme { com.music.spotui.ui.components.ProvideWindowSize {
                    val accountStatus by com.music.spotui.data.repository.AccountRepository.status.collectAsState()
                    var showingYtmLogin by androidx.compose.runtime.remember { mutableStateOf(false) }
                    androidx.compose.runtime.LaunchedEffect(accountStatus.spotifyConnected, accountStatus.hasAnyAccount, enteredApp) {
                        spotifySignedIn = accountStatus.spotifyConnected
                        if (!accountStatus.hasAnyAccount) {
                            enteredApp = false
                        } else if (enteredApp) {
                            pendingDeepLink?.let { deferred ->
                                pendingDeepLink = null
                                executeDeepLinkTarget(deferred, accountStatus)
                            }
                        }
                    }
                    // Re-checked when the window changes (unfolded, moved to DeX, split screen).
                    val config = androidx.compose.ui.platform.LocalConfiguration.current
                    androidx.compose.runtime.LaunchedEffect(config.smallestScreenWidthDp, config.screenLayout) {
                        requestedOrientation = orientationFor(config)
                    }
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                        when {
                            enteredApp && setupNeeded -> com.music.spotui.ui.screens.SetupScreen(
                                onDone = { setupNeeded = false },
                            )
                            enteredApp -> if (tv) com.music.spotui.ui.tv.TvApp() else App()
                            connecting -> ConnectingScreen()
                            else -> WelcomeScreen(
                                status = accountStatus,
                                onSpotifyLogin = { showLogin() },
                                onYtmLogin = { showingYtmLogin = true },
                                onContinue = {
                                    if (accountStatus.hasAnyAccount) {
                                        enteredApp = true
                                    }
                                },
                            )
                        }
                        if (showingYtmLogin) {
                            com.music.spotui.ui.components.YtmSignInDialog(
                                onDismiss = { showingYtmLogin = false },
                            )
                        }
                        // The sign-in page opening (the app's own screen, never a white page) or not coming (an
                        // error with Try again, never a page that stays blank): over whatever is under it.
                        if (showingLogin) {
                            val load by MyspotiRuntime.host.loginLoad.collectAsState()
                            when {
                                load == LoginLoad.FAILED || loginProblem -> LoginProblemScreen(onRetry = {
                                    if (load == LoginLoad.FAILED) MyspotiRuntime.host.retryLogin()
                                    else { loginProblem = false; MyspotiRuntime.host.openLogin() }
                                })
                                load == LoginLoad.LOADING -> ConnectingScreen()
                                // On Spotify's page itself: a way to a diagnostic report (the settings are out of reach).
                                else -> com.music.spotui.ui.components.LoginHelpButton()
                            }
                        }
                        // "Ask each time": the download quality question, above every screen.
                        com.music.spotui.ui.components.DownloadAskHost()
                        // An extension about to change the Spotify account waits for the user's yes.
                        com.music.spotui.extensions.ExtensionConfirmHost()
                        // An extension's sign-in page, in a web view of its own.
                        com.music.spotui.extensions.ExtensionAuthHost()
                        // Beta and dev builds only: hold the faint dot to copy the recent logs.
                        if (app.myspoti.engine.BuildConfig.VERSION_NAME.contains("-beta") || app.myspoti.engine.BuildConfig.DEBUG)
                            com.music.spotui.ui.components.BetaLogButton(
                                androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomEnd))
                        // Picture-in-picture: the clip alone, over the app (which stays composed underneath,
                        // so coming back finds the same screen).
                        if (inPip) {
                            if (pipSong) com.music.spotui.ui.components.PipSong() else com.music.spotui.ui.components.PipVideo()
                        }
                    }
                } }
            }
        }
        root.addView(compose, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        // Haptics (buttons, likes, the debug icon) go through this window.
        com.music.spotui.di.Haptics.attach(compose)
        // Debug builds: `am start ... --ez showPlayer true` shows the Web Player page full screen.
        val debuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        MyspotiRuntime.host.attach(root, visible = debuggable && intent.getBooleanExtra("showPlayer", false))
        com.music.spotui.di.YtmSessionManager.attach(root)
        // A new activity while the sign-in page is open (the system let the old one go while the user
        // read the e-mail code): the page is still there and is put back in front as it was left.
        if (!spotifySignedIn && savedInstanceState?.getBoolean("showingLogin") == true && MyspotiRuntime.loginRequired.value) {
            showingLogin = true
            MyspotiRuntime.host.attach(root, visible = true)
        }
        watchSession()
        watchLoginReturn()
        watchLogout()
        watchSwitch()
        lifecycleScope.launch {
            com.music.spotui.di.SessionActions.spotifyLoginRequested.collect {
                showLogin()
            }
        }
        // On the sign-in page of an added account (or of one whose session was gone), back goes to
        // the account used before instead of leaving the app on a page with no account.
        // Enabled only then, so back keeps its system behaviour (and its predictive animation) elsewhere.
        val backToAccount = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (enteredApp && showingLogin) {
                    hideLogin()
                    return
                }
                if (!com.music.spotui.di.SessionActions.backToPreviousAccount(this@MainActivity)) return
                MyspotiRuntime.host.accounts.list.value.current?.name?.let {
                    android.widget.Toast.makeText(this@MainActivity, getString(R.string.accounts_back_to, it), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, backToAccount)
        lifecycleScope.launch {
            combine(androidx.compose.runtime.snapshotFlow { showingLogin && !connecting }, MyspotiRuntime.host.accounts.list) { login, list ->
                login && ((enteredApp && com.music.spotui.data.repository.AccountRepository.status.value.hasAnyAccount) ||
                    (MyspotiRuntime.host.multiProfile && list.others.isNotEmpty()))
            }.collect { backToAccount.isEnabled = it }
        }
        // Only on a fresh start: on recreation (theme, locale, process restore)
        // the same intent would play its link again. New links arrive in onNewIntent.
        if (savedInstanceState == null) handle(intent)
    }

    /**
     * The rotation setting applies to phones only: tablets, unfolded foldables, split screen and
     * Samsung DeX windows follow the window (a forced portrait there letterboxes or rotates a
     * desktop window).
     */
    private fun orientationFor(config: android.content.res.Configuration): Int {
        val large = tv || config.smallestScreenWidthDp >= 600 || isInMultiWindowMode || isDesktopMode(config)
        return if (large) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    /** Samsung DeX (its own Configuration field), or a desktop-class window (Android 16 desktop windowing). */
    private fun isDesktopMode(config: android.content.res.Configuration): Boolean {
        val dex = runCatching {
            val c = config.javaClass
            c.getField("SEM_DESKTOP_MODE_ENABLED").getInt(c) == c.getField("semDesktopModeEnabled").getInt(config)
        }.getOrDefault(false)
        return dex || (config.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) == android.content.res.Configuration.UI_MODE_TYPE_DESK
    }

    /**
     * Keyboard shortcuts with a keyboard attached (DeX, tablets): keys the pages leave unused
     * (a text field takes its own space, a focused button its own Enter). Space plays or pauses,
     * media keys drive the player, Ctrl + arrows (and plain arrows nothing else took) seek 10 s.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("showingLogin", showingLogin)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (enteredApp && !inPip && handleShortcut(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }

    // Ctrl + arrows before the pages: plain arrows move the keyboard focus there.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.isCtrlPressed && enteredApp && !inPip &&
            (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            && handleShortcut(event.keyCode, event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleShortcut(keyCode: Int, event: android.view.KeyEvent): Boolean {
        val player = com.music.spotui.di.SongPlayer
        if (com.music.spotui.di.Graph.currentSongState.title.value.isBlank()) return false
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_SPACE, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (event.repeatCount == 0) { if (player.isPlaying()) player.pause(by = "keyboard") else player.play(by = "keyboard") }
            }
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> if (event.repeatCount == 0) player.play(by = "keyboard")
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> if (event.repeatCount == 0) player.pause(by = "keyboard")
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> if (event.repeatCount == 0) player.next(by = "keyboard")
            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (event.repeatCount == 0) player.previous(by = "keyboard")
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> player.skipBy(-10_000L)
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> player.skipBy(10_000L)
            else -> return false
        }
        return true
    }

    // Leaving the app (Home, recents) while a music video plays: it goes on in a small window.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val mv = com.music.spotui.video.MusicVideoController
        if (!com.music.spotui.di.SongPlayer.isPlaying() || isInPictureInPictureMode) return
        if (!com.music.spotui.data.preferences.MusicVideoPref.on || !mv.on.value || mv.player == null) {
            // No clip: the song itself, when the Picture-in-picture setting is on.
            // Not on a TV: the app there is a full-screen player already.
            if (tv || !enteredApp || !com.music.spotui.ui.components.SongPip.wanted()) return
            pipSong = true
            if (!runCatching { enterPictureInPictureMode(com.music.spotui.ui.components.SongPip.params(this)) }.getOrDefault(false)) pipSong = false
            return
        }
        pipSong = false
        val ratio = mv.aspect.floatValue.coerceIn(0.5f, 2.3f)
        runCatching {
            enterPictureInPictureMode(
                android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(android.util.Rational((ratio * 1000).toInt(), 1000))
                    .build(),
            )
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (!pipSong) com.music.spotui.video.MusicVideoController.inPip.value = isInPictureInPictureMode
        if (isInPictureInPictureMode && pipSong) {
            if (pipReceiver == null) pipReceiver = com.music.spotui.ui.components.SongPip.listen(this)
            // Play and pause swap on the window's middle button as the music stops and starts.
            pipWatch?.cancel()
            pipWatch = lifecycleScope.launch {
                androidx.compose.runtime.snapshotFlow { com.music.spotui.di.Graph.currentSongState.playingState.value }.collect {
                    runCatching { setPictureInPictureParams(com.music.spotui.ui.components.SongPip.params(this@MainActivity)) }
                }
            }
        } else if (!isInPictureInPictureMode) {
            pipWatch?.cancel(); pipWatch = null
            pipReceiver?.let { runCatching { unregisterReceiver(it) } }
            pipReceiver = null
            pipSong = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    // The clip player follows the app on screen: paused with its side jobs in the background.
    override fun onStart() {
        // Beta and dev builds only, like the log button: a stable release has no freeze reports to read.
        if (app.myspoti.engine.BuildConfig.VERSION_NAME.contains("-beta") || app.myspoti.engine.BuildConfig.DEBUG) app.myspoti.host.android.MainThreadWatch.start()
        super.onStart()
        com.music.spotui.video.MusicVideoController.onForeground()
        // The song shown may have been liked or unliked in another app meanwhile.
        com.music.spotui.di.SongPlayer.refreshLikedIfStale()
        // Asked for over adb (TestControlReceiver's "screenon"): One UI ignores the huge
        // `screen_off_timeout`, so a long unattended run holds the screen on from in here.
        if (prefs.getBoolean("keep_screen_on", false)) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStop() {
        super.onStop()
        // The sign-in is only in memory until the WebView saves it: leaving the app (and being swiped away) must not lose it.
        MyspotiRuntime.host.flushCookies()
        app.myspoti.host.android.MainThreadWatch.stop()
        if (shouldFlushListenOnStop(
                isChangingConfigurations = isChangingConfigurations,
                serviceRunning = app.myspoti.host.android.PlaybackService.isRunning,
                isPlaying = com.music.spotui.di.SongPlayer.isPlaying(),
            )
        ) {
            com.music.spotui.di.SongPlayer.flushListenSession()
        }
        if (!isChangingConfigurations) com.music.spotui.video.MusicVideoController.onBackground()
    }

    override fun onDestroy() {
        pipReceiver?.let { runCatching { unregisterReceiver(it) } }
        pipReceiver = null
        // The process-wide WebView lives in this activity's root while attached:
        // detach it, or view.parent -> root keeps the destroyed activity (and its
        // whole view tree) alive for the rest of the playback session.
        MyspotiRuntime.host.detach(root)
        com.music.spotui.di.YtmSessionManager.detach(root)
        super.onDestroy()
    }

    /** Spotify's login page, full screen, until the Web Player comes back signed in. */
    private fun showLogin() {
        showingLogin = true
        MyspotiRuntime.host.attach(root, visible = true)
        MyspotiRuntime.host.openLogin()
    }

    private fun hideLogin() {
        showingLogin = false
        loginProblem = false
        MyspotiRuntime.host.attach(root, visible = false)
    }

    /**
     * The token says signed in: the screens take over from the sign-in page. One door for the three
     * places that find the session (the wait after the page came back, the return from the e-mail
     * app, the player becoming ready). The wait used to hand the screen over without telling the
     * app it was signed in, which only the player's ready signal did: when that signal had already
     * come and gone, the loading screen stayed for ever (nothing else sets [signedIn]).
     */
    private fun sessionConfirmed() {
        // Another door already started the screens over: this activity is on its way out.
        if (isFinishing) return
        loginProblem = false
        if (com.music.spotui.di.SessionActions.signedOut.value || com.music.spotui.di.SessionActions.switching.value) {
            // Signed in again after a logout or an account switch, maybe as someone else: start the
            // screens over (a new activity also drops their view models).
            val wasAdding = com.music.spotui.di.SessionActions.addingAccount
            val wasSwitching = com.music.spotui.di.SessionActions.switching.value
            val alreadyEntered = enteredApp
            com.music.spotui.di.SessionActions.signedIn()
            prefs.edit().putBoolean("LoggedIn", true).apply()
            spotifySignedIn = true
            com.music.spotui.data.api.ProfileCache.ensure(applicationContext)
            MyspotiRuntime.host.flushCookies()
            MyspotiRuntime.host.attach(root, visible = false)
            if (wasAdding || wasSwitching || alreadyEntered) {
                startActivity(Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                finish()
                return
            }
            connecting = false
            if (showingLogin) hideLogin()
            return
        }
        // Whose session this is, read now when not known (a session lost before may have been
        // another account's): the likes kept for later and the downloads go by it.
        com.music.spotui.data.api.ProfileCache.ensure(applicationContext)
        // The player reports ready on every page load: only a change is a session being established.
        if (!spotifySignedIn || showingLogin || connecting) {
            Logbook.log("session established: player shown")
            MyspotiRuntime.host.flushCookies()
        }
        if (!spotifySignedIn) {
            prefs.edit().putBoolean("LoggedIn", true).apply()
            spotifySignedIn = true
        }
        com.music.spotui.data.repository.AccountRepository.onSpotifyConnected()
        connecting = false
        if (showingLogin) hideLogin()
    }

    /** Logout: return to WelcomeScreen (06) or open Spotify login when adding an account. */
    private fun watchLogout() {
        lifecycleScope.launch {
            com.music.spotui.di.SessionActions.signedOut.collect { out ->
                if (out) {
                    spotifySignedIn = false
                    if (com.music.spotui.di.SessionActions.addingAccount) {
                        enteredApp = false
                        showingLogin = true
                        MyspotiRuntime.host.attach(root, visible = true)
                    } else if (!com.music.spotui.data.repository.AccountRepository.status.value.hasAnyAccount) {
                        enteredApp = false
                        showingLogin = false
                        MyspotiRuntime.host.attach(root, visible = false)
                    }
                }
            }
        }
    }

    /**
     * An account switch: the page is rebuilt on the other account's profile, hidden, while the app's
     * own loading screen shows. Its session confirmed, the screens start over ([sessionConfirmed]).
     * Spotify's sign-in page instead (that account's session is gone), or no session in time: the
     * sign-in page is shown, as for any sign-in.
     */
    private fun watchSwitch() {
        lifecycleScope.launch {
            com.music.spotui.di.SessionActions.switching.collect { on ->
                if (!on) return@collect
                spotifySignedIn = false
                enteredApp = false
                showingLogin = false
                loginProblem = false
                connecting = true
                MyspotiRuntime.host.attach(root, visible = false)
                loginWait?.cancel()
                loginWait = launch {
                    // The old page's state may still be published for a moment: the new one is looked at.
                    kotlinx.coroutines.delay(1_000)
                    val wait = SessionWait(SESSION_WAIT_MS, SESSION_LOAD_MAX_MS)
                    var last = android.os.SystemClock.elapsedRealtime()
                    while (!wait.expired) {
                        if (MyspotiRuntime.host.loginRequired.value) break
                        val ready = MyspotiRuntime.spotify.ready.value
                        val answer = if (ready) runCatching { MyspotiRuntime.isSignedIn() } else null
                        if (answer?.getOrNull() == true) { sessionConfirmed(); return@launch }
                        // An anonymous token: that account's session is gone.
                        if (answer?.getOrNull() == false) break
                        kotlinx.coroutines.delay(500)
                        val now = android.os.SystemClock.elapsedRealtime()
                        wait.tick(now - last, lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED), MyspotiRuntime.spotify.ready.value)
                        last = now
                    }
                    Logbook.log("account switch: no session on that account, sign-in page shown")
                    connecting = false
                    // Its sign-in, on its own profile: a session still good there comes straight back.
                    showLogin()
                }
            }
        }
    }

    /**
     * Spotify sent the user back to the player: the page is hidden now, the session follows.
     *
     * The address is not a session. The page comes back to open.spotify.com while its token is
     * still anonymous when the login never finished (the e-mail step that hangs — the reported
     * "stuck on the e-mail screen"), and hiding the page on that alone left a spinner that never
     * stopped. The return is bounded: no token after [SESSION_WAIT_MS], the login page comes back.
     */
    private fun watchLoginReturn() {
        lifecycleScope.launch {
            MyspotiRuntime.host.url.collect { url ->
                val backOnPlayer = url.startsWith("https://open.spotify.com") && !url.contains("/login")
                if (!(showingLogin && backOnPlayer)) {
                    // Spotify sent the page to its sign-in again while the waiting screen covered it: the
                    // wait is over and the page is shown. It stayed hidden, with the loading screen on, until
                    // the old wait ran out and reloaded the sign-in page under the user.
                    if (showingLogin && connecting && MyspotiRuntime.host.loginRequired.value) {
                        loginWait?.cancel()
                        connecting = false
                        MyspotiRuntime.host.veil(false)
                    }
                    return@collect
                }
                // Spotify's desktop player is not shown while the session is confirmed: the app's
                // waiting screen is, behind the page made transparent (reported: it flashed).
                connecting = true
                loginProblem = false
                MyspotiRuntime.host.veil(true)
                // The address is not a session — and it comes back to open.spotify.com as soon as the
                // user leaves the app to read the sign-in e-mail. Hiding the page here showed an
                // anonymous player: an app that looked signed in with nothing playable (reported).
                // The login page therefore stays in FRONT until a real token exists.
                loginWait?.cancel()
                loginWait = launch {
                    val wait = SessionWait(SESSION_WAIT_MS, SESSION_LOAD_MAX_MS)
                    var last = android.os.SystemClock.elapsedRealtime()
                    while (!wait.expired) {
                        if (runCatching { MyspotiRuntime.isSignedIn() }.getOrDefault(false)) {
                            sessionConfirmed()
                            return@launch
                        }
                        kotlinx.coroutines.delay(500)
                        // Real time, counted only while the user is looking at the app: away to read the
                        // e-mail, the sign-in page must not be reset under them. Nor while the player is
                        // still loading: it answers nothing before its bridge is ready, which takes 10 s
                        // and more on a slow device (a DAP, a low-end Xiaomi). Counted from the address
                        // alone, the wait ran out under a page that was still booting and put the sign-in
                        // page back: the reported loop to the login page. And by turns of this loop, not
                        // by the clock, a page that left each token request waiting its 20 s made the
                        // minute last 40.
                        val now = android.os.SystemClock.elapsedRealtime()
                        wait.tick(now - last, lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
                            MyspotiRuntime.spotify.ready.value)
                        last = now
                    }
                    connecting = false
                    if (wait.playerNeverReady) {
                        // Not signed out: the player never started. The sign-in page would send it straight
                        // back here (the cookies are good), minute after minute: the reported loop.
                        Logbook.log("no session after ${wait.elapsedMs / 1000} s: the player never became ready (waited ${wait.waitedMs / 1000} s with it ready)")
                        loginProblem = true
                    } else {
                        Logbook.log("no session ${SESSION_WAIT_MS / 1000} s after the player came back: sign-in page restored")
                        // The page may now be the anonymous player: send it back to the e-mail step so the
                        // user is not left where nothing plays.
                        if (!showingLogin) showLogin() else MyspotiRuntime.host.openLogin()
                    }
                }
            }
        }
    }

    /**
     * Back from the e-mail app: the session may have been established while away, or the page may
     * have reloaded into the anonymous player. Only the token decides — never the address.
     */
    override fun onResume() {
        super.onResume()
        com.music.spotui.data.offline.NetworkMonitor.onAppForegrounded()
        if (!showingLogin) return
        lifecycleScope.launch {
            if (MyspotiRuntime.awaitSignedIn(1_500)) {
                Logbook.log("back with a session")
                sessionConfirmed()
            } else if (showingLogin && loginWait?.isActive != true && MyspotiRuntime.spotify.ready.value &&
                MyspotiRuntime.host.url.value.let { it.startsWith("https://open.spotify.com") && !it.contains("/login") }) {
                // Ready: a player still booting has not answered yet, and is left to watchLoginReturn.
                Logbook.log("back without a session: sign-in page restored")
                MyspotiRuntime.host.openLogin()
            }
        }
    }

    /**
     * Signed in = the Web Player is ready with a user token. A Spotify login page while
     * signed in (expired session) brings the page back to the front.
     */
    private fun watchSession() {
        val api = MyspotiRuntime.spotify
        lifecycleScope.launch {
            combine(api.ready, MyspotiRuntime.loginRequired) { ready, login -> ready to login }.collect { (ready, login) ->
                when {
                    login && !showingLogin && spotifySignedIn -> {
                        // The session expired: whoever signs in on that page may be another account.
                        spotifySignedIn = false
                        com.music.spotui.di.SessionActions.sessionLost()
                        if (!com.music.spotui.data.repository.AccountRepository.status.value.hasAnyAccount) {
                            enteredApp = false
                            showLogin()
                        }
                    }
                    ready && !login -> {
                        val answer = runCatching { MyspotiRuntime.isSignedIn() }
                        when (sessionCheck(answer)) {
                            SessionCheck.SIGNED_IN -> sessionConfirmed()
                            // The session is kept as it is: the next page load asks again.
                            SessionCheck.UNKNOWN -> Logbook.log("session check failed (${answer.exceptionOrNull()?.message}): session kept")
                            SessionCheck.SIGNED_OUT -> if (spotifySignedIn) {
                                // The pref said "signed in", the token says anonymous: only the token
                                // counts.
                                Logbook.log("anonymous token while the app thought it was signed in: back to the sign-in page")
                                prefs.edit().putBoolean("LoggedIn", false).apply()
                                spotifySignedIn = false
                                connecting = false
                                com.music.spotui.di.SessionActions.sessionLost()
                                if (!com.music.spotui.data.repository.AccountRepository.status.value.hasAnyAccount) {
                                    enteredApp = false
                                    showLogin()
                                }
                            }
                        }
                    }
                }
            }
        }
    }


    /** Spotify & YouTube Music links open their page or play their track; unsupported URLs fall back to browser. */
    private fun handle(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val link = intent.data?.toString() ?: return
                // A collaborative-playlist invitation (…?pt=) or a spotify.link short link: kept / resolved there.
                if (com.music.spotui.data.api.InviteLinks.handle(link)) return
                val account = com.music.spotui.data.repository.AccountRepository.status.value
                when (val action = resolveDeepLinkAction(link, account)) {
                    is DeepLinkAction.PodcastsDisabled -> {
                        android.widget.Toast.makeText(this, "Подкасты временно отключены", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    is DeepLinkAction.DeferUntilSignedIn -> {
                        pendingDeepLink = action.target
                        android.widget.Toast.makeText(this, "Войдите в аккаунт, чтобы открыть ссылку", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    is DeepLinkAction.RequireService -> {
                        val msg = if (action.service == com.music.spotui.data.repository.ServiceSource.YTM) {
                            "Подключите YouTube Music в настройках"
                        } else {
                            "Подключите Spotify в настройках"
                        }
                        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                    is DeepLinkAction.OpenInBrowser -> openInExternalBrowser(action.url)
                    is DeepLinkAction.OpenPage -> com.music.spotui.data.api.InviteLinks.page.value = action.uri
                    is DeepLinkAction.PlayYtmTrack -> playYtmDeepLinkTrack(action.videoId)
                    is DeepLinkAction.PlaySpotifyTrack -> playSpotifyDeepLinkTrack(action.uri, action.isEpisode)
                }
            }
            android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH -> {
                val query = intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty()
                if (query.isNotBlank()) lifecycleScope.launch { AutoBrowser.playFromSearch(query) }
            }
        }
    }

    private fun executeDeepLinkTarget(
        target: DeepLinkTarget,
        account: com.music.spotui.data.repository.AccountStatus,
    ) {
        when (val action = resolveDeepLinkActionForTarget(target, account)) {
            is DeepLinkAction.OpenPage -> com.music.spotui.data.api.InviteLinks.page.value = action.uri
            is DeepLinkAction.PlayYtmTrack -> playYtmDeepLinkTrack(action.videoId)
            is DeepLinkAction.PlaySpotifyTrack -> playSpotifyDeepLinkTrack(action.uri, action.isEpisode)
            is DeepLinkAction.RequireService -> {
                val msg = if (action.service == com.music.spotui.data.repository.ServiceSource.YTM) {
                    "Подключите YouTube Music в настройках"
                } else {
                    "Подключите Spotify в настройках"
                }
                android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
            }
            else -> Unit
        }
    }

    private fun playSpotifyDeepLinkTrack(uri: String, isEpisode: Boolean) {
        val target = if (isEpisode) "episode:" + uri.removePrefix("spotify:episode:") else uri
        val id = uri.removePrefix("spotify:track:")
        if (!isEpisode && !com.music.spotui.data.offline.OfflineStore.isOnline(this) &&
            com.music.spotui.data.offline.OfflineStore.isDownloaded(id)
        ) {
            com.music.spotui.di.OfflineSwitchController.onOnlinePlayFailed(id)
        } else {
            com.music.spotui.di.SongPlayer.playSong(target)
        }
    }

    private fun playYtmDeepLinkTrack(videoId: String) {
        val trackUri = "ytmusic:track:$videoId"
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val resolved = runCatching { com.music.spotui.di.YtmSessionManager.metadata.track(trackUri) }.getOrNull()
            val item = com.music.spotui.data.repository.DualTrackItem(
                id = videoId,
                uri = trackUri,
                title = resolved?.name?.takeIf { it.isNotBlank() } ?: "YouTube Music",
                artist = resolved?.artists?.joinToString(", ") { it.name }.orEmpty(),
                album = resolved?.album?.name.orEmpty(),
                coverUri = app.myspoti.api.resolveYtmCoverUri(
                    resolved?.images?.maxByOrNull { it.width ?: 0 }?.url.orEmpty(),
                    trackUri,
                ),
                durationMs = resolved?.durationMs ?: 0L,
                service = com.music.spotui.data.repository.ServiceSource.YTM,
                playUrl = trackUri,
                explicit = resolved?.explicit == true,
            )
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                com.music.spotui.di.YtmPlayback.playDualTrack(item)
            }
        }
    }

    /** Opens an unsupported HTTP(S) deep link in an external browser without looping back to this app. */
    private fun openInExternalBrowser(url: String) {
        val parsed = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return
        if (parsed.scheme != "http" && parsed.scheme != "https") return
        val probe = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val candidates = packageManager.queryIntentActivities(probe, 0)
            .mapNotNull { it.activityInfo }
            .filter { it.packageName != packageName }
        val chosen = candidates.firstOrNull() ?: return
        val external = Intent(Intent.ACTION_VIEW, parsed)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setClassName(chosen.packageName, chosen.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(external) }
    }
}

internal data class DeepLinkTarget(
    val service: com.music.spotui.data.repository.ServiceSource,
    val kind: String,
    val id: String,
    val uri: String,
)

internal sealed interface DeepLinkAction {
    data class PlaySpotifyTrack(val uri: String, val isEpisode: Boolean) : DeepLinkAction
    data class PlayYtmTrack(val videoId: String) : DeepLinkAction
    data class OpenPage(val uri: String) : DeepLinkAction
    data class DeferUntilSignedIn(val target: DeepLinkTarget) : DeepLinkAction
    data class RequireService(
        val service: com.music.spotui.data.repository.ServiceSource,
        val target: DeepLinkTarget,
    ) : DeepLinkAction
    data class PodcastsDisabled(val uri: String) : DeepLinkAction
    data class OpenInBrowser(val url: String) : DeepLinkAction
}

private val SPOTIFY_LINK_RE =
    Regex("""(?:open|www|play)\.spotify\.com/(?:intl-[a-z-]+/)?(track|album|playlist|artist|show|episode)/([A-Za-z0-9]{22})""")
private val YT_VIDEO_ID_RE = Regex("""^[A-Za-z0-9_-]{11}$""")
private val YT_PLAYLIST_ID_RE = Regex("""^[A-Za-z0-9_-]{2,}$""")
private val YT_BROWSE_ALBUM_RE = Regex("""^MPREb_[A-Za-z0-9_-]+$""")
private val YT_CHANNEL_ID_RE = Regex("""^(?:UC|MPAD)[A-Za-z0-9_-]{6,}$""")

/** Parses Spotify and YouTube Music / YouTube deep-link URLs into a canonical [DeepLinkTarget]. */
internal fun parseDeepLink(link: String): DeepLinkTarget? {
    val trimmed = link.trim()
    if (trimmed.isBlank()) return null

    SPOTIFY_LINK_RE.find(trimmed)?.let { m ->
        val kind = m.groupValues[1]
        val id = m.groupValues[2]
        return DeepLinkTarget(
            service = com.music.spotui.data.repository.ServiceSource.SPOTIFY,
            kind = kind,
            id = id,
            uri = "spotify:$kind:$id",
        )
    }

    val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.lowercase() ?: return null
    val path = uri.rawPath.orEmpty()
    val segments = path.split('/').filter { it.isNotBlank() }
    val params = parseQueryParams(uri.rawQuery)

    if (host == "youtu.be") {
        val vid = segments.firstOrNull().orEmpty()
        return if (YT_VIDEO_ID_RE.matches(vid)) {
            DeepLinkTarget(com.music.spotui.data.repository.ServiceSource.YTM, "track", vid, "ytmusic:track:$vid")
        } else null
    }

    val isYtmHost = host == "music.youtube.com"
    val isYtHost = host == "youtube.com" || host == "www.youtube.com" || host == "m.youtube.com"
    if (!isYtmHost && !isYtHost) return null

    val first = segments.firstOrNull()?.lowercase().orEmpty()
    return when (first) {
        "watch" -> {
            val vid = params["v"].orEmpty()
            val list = params["list"].orEmpty().removePrefix("VL")
            when {
                YT_VIDEO_ID_RE.matches(vid) ->
                    DeepLinkTarget(com.music.spotui.data.repository.ServiceSource.YTM, "track", vid, "ytmusic:track:$vid")
                vid.isBlank() && YT_PLAYLIST_ID_RE.matches(list) ->
                    DeepLinkTarget(com.music.spotui.data.repository.ServiceSource.YTM, "playlist", list, "ytmusic:playlist:$list")
                else -> null
            }
        }
        "playlist" -> {
            val list = params["list"].orEmpty().removePrefix("VL")
            if (YT_PLAYLIST_ID_RE.matches(list)) {
                DeepLinkTarget(com.music.spotui.data.repository.ServiceSource.YTM, "playlist", list, "ytmusic:playlist:$list")
            } else null
        }
        "browse" -> if (isYtmHost) {
            val browseId = segments.getOrNull(1).orEmpty()
            when {
                YT_BROWSE_ALBUM_RE.matches(browseId) ->
                    DeepLinkTarget(com.music.spotui.data.repository.ServiceSource.YTM, "album", browseId, "ytmusic:album:$browseId")
                YT_CHANNEL_ID_RE.matches(browseId) ->
                    DeepLinkTarget(com.music.spotui.data.repository.ServiceSource.YTM, "artist", browseId, "ytmusic:artist:$browseId")
                browseId.startsWith("VL") && YT_PLAYLIST_ID_RE.matches(browseId.removePrefix("VL")) -> {
                    val clean = browseId.removePrefix("VL")
                    DeepLinkTarget(com.music.spotui.data.repository.ServiceSource.YTM, "playlist", clean, "ytmusic:playlist:$clean")
                }
                else -> null
            }
        } else null
        "channel" -> if (isYtmHost) {
            val channelId = segments.getOrNull(1).orEmpty()
            if (YT_CHANNEL_ID_RE.matches(channelId)) {
                DeepLinkTarget(com.music.spotui.data.repository.ServiceSource.YTM, "artist", channelId, "ytmusic:artist:$channelId")
            } else null
        } else null
        else -> null
    }
}

private fun parseQueryParams(rawQuery: String?): Map<String, String> {
    if (rawQuery.isNullOrBlank()) return emptyMap()
    val out = LinkedHashMap<String, String>()
    for (part in rawQuery.split('&')) {
        val eq = part.indexOf('=')
        if (eq <= 0) continue
        val key = runCatching { java.net.URLDecoder.decode(part.substring(0, eq), "UTF-8") }.getOrDefault(part.substring(0, eq))
        val value = runCatching { java.net.URLDecoder.decode(part.substring(eq + 1), "UTF-8") }.getOrDefault(part.substring(eq + 1))
        out[key] = value
    }
    return out
}

internal fun shouldFlushListenOnStop(
    isChangingConfigurations: Boolean,
    serviceRunning: Boolean,
    isPlaying: Boolean,
): Boolean = !isChangingConfigurations && !serviceRunning && !isPlaying

internal fun resolveDeepLinkAction(
    link: String,
    account: com.music.spotui.data.repository.AccountStatus,
    podcastsEnabled: Boolean = com.music.spotui.data.api.Features.PODCASTS,
): DeepLinkAction {
    val target = parseDeepLink(link) ?: return DeepLinkAction.OpenInBrowser(link)
    return resolveDeepLinkActionForTarget(target, account, podcastsEnabled)
}

internal fun resolveDeepLinkActionForTarget(
    target: DeepLinkTarget,
    account: com.music.spotui.data.repository.AccountStatus,
    podcastsEnabled: Boolean = com.music.spotui.data.api.Features.PODCASTS,
): DeepLinkAction {
    if (!podcastsEnabled && target.service == com.music.spotui.data.repository.ServiceSource.SPOTIFY &&
        (target.kind == "show" || target.kind == "episode")
    ) {
        return DeepLinkAction.PodcastsDisabled(target.uri)
    }
    if (!account.hasAnyAccount) {
        return DeepLinkAction.DeferUntilSignedIn(target)
    }
    if (target.service == com.music.spotui.data.repository.ServiceSource.SPOTIFY && !account.spotifyConnected) {
        return DeepLinkAction.RequireService(com.music.spotui.data.repository.ServiceSource.SPOTIFY, target)
    }
    if (target.service == com.music.spotui.data.repository.ServiceSource.YTM && !account.ytmConnected && target.kind != "track") {
        return DeepLinkAction.RequireService(com.music.spotui.data.repository.ServiceSource.YTM, target)
    }
    return when (target.service) {
        com.music.spotui.data.repository.ServiceSource.YTM -> when (target.kind) {
            "track" -> DeepLinkAction.PlayYtmTrack(target.id)
            else -> DeepLinkAction.OpenPage(target.uri)
        }
        com.music.spotui.data.repository.ServiceSource.SPOTIFY -> when (target.kind) {
            "track" -> DeepLinkAction.PlaySpotifyTrack(target.uri, isEpisode = false)
            "episode" -> DeepLinkAction.PlaySpotifyTrack(target.uri, isEpisode = true)
            else -> DeepLinkAction.OpenPage(target.uri)
        }
    }
}

/** Shown between Spotify's login page and the first screen. */
@androidx.compose.runtime.Composable
private fun ConnectingScreen() {
    androidx.compose.foundation.layout.Box(
        androidx.compose.ui.Modifier.fillMaxSize().background(com.music.spotui.ui.theme.AppBackground),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        androidx.compose.material3.CircularProgressIndicator(color = com.music.spotui.ui.theme.AppAccent)
        // Reported: a loading that never ends after the sign-in. Past a long wait, a way to a report.
        var long by androidx.compose.runtime.remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(12_000); long = true }
        if (long) com.music.spotui.ui.components.LoginReportLink(
            Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 24.dp))
    }
}

/** The sign-in page did not come (or the player did not start after it): what happened, and a way to go again. */
@androidx.compose.runtime.Composable
private fun LoginProblemScreen(onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(com.music.spotui.ui.theme.AppBackground).systemBarsPadding().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.login_failed_title), color = com.music.spotui.ui.theme.AppText, fontFamily = com.music.spotui.ui.theme.AppSans,
            fontWeight = FontWeight.Bold, fontSize = 20.sp, textAlign = TextAlign.Center)
        Text(stringResource(R.string.login_failed_detail), color = com.music.spotui.ui.theme.AppText.copy(alpha = 0.6f), fontFamily = com.music.spotui.ui.theme.AppSans,
            fontSize = 15.sp, lineHeight = 21.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp, bottom = 28.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(50))
                .background(com.music.spotui.ui.theme.AppAccent).clickable(onClick = onRetry),
        ) {
            Text(stringResource(R.string.retry_button), color = Color.Black, fontFamily = com.music.spotui.ui.theme.AppSans,
                fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
        com.music.spotui.ui.components.LoginReportLink(Modifier.padding(top = 12.dp))
    }
}
