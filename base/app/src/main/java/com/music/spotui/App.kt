package com.music.spotui

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.activity.compose.BackHandler
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.ui.navigation.MainBottomNavigation
import com.music.spotui.ui.navigation.ModeSwitcherOverlay
import com.music.spotui.ui.navigation.MyNavHost
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.navigateSingleTop
import com.music.spotui.ui.navigation.shouldFallbackToHomeOnModeChange


@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
fun App() {
    val navController = rememberNavController()

    // Debug and beta builds: `myspoti-cli nav <route>` (see CliReceiver).
    LaunchedEffect(Unit) { com.music.spotui.cli.CliReceiver.nav.collect { r -> runCatching { navController.navigate(r) } } }
    // A page the onboarding asked for ("See the extensions").
    LaunchedEffect(Unit) {
        com.music.spotui.ui.screens.Setup.openAfter?.let { r -> com.music.spotui.ui.screens.Setup.openAfter = null; runCatching { navController.navigate(r) } }
    }

    // "See the extensions" in the dialog a download shows when no download extension is installed.
    LaunchedEffect(Unit) { com.music.spotui.ui.components.DownloadAsk.openRoute.collect { r -> runCatching { navController.navigateSingleTop(r) } } }

    // The playlists at the top of the library, fetched ahead on Wi-Fi (see PagePrefetch).
    LaunchedEffect(Unit) { com.music.spotui.data.api.PagePrefetch.start() }

    // A collaborative-playlist invitation was opened (see InviteLinks): its playlist page offers "Join".
    val invite by com.music.spotui.data.api.InviteLinks.pending.collectAsState()
    LaunchedEffect(invite) {
        val i = invite?.takeIf { !it.opened } ?: return@LaunchedEffect
        app.myspoti.host.android.MyspotiRuntime.api.ready.first { it }
        i.opened = true
        navController.navigateSingleTop(com.music.spotui.ui.navigation.playlistRoute(i.playlistId))
    }

    // A Blend invitation was opened (see InviteLinks): who invites, and "Join", over the app.
    val blendLink by com.music.spotui.data.api.InviteLinks.blend.collectAsState()
    blendLink?.let { link ->
        com.music.spotui.ui.screens.BlendInviteSheet(link, navController) {
            if (com.music.spotui.data.api.InviteLinks.blend.value === link) com.music.spotui.data.api.InviteLinks.blend.value = null
        }
    }

    // Genius's explanations of the song playing, read while it starts: ready when the lyrics open.
    val geniusLang = com.music.spotui.ui.components.readerLanguage()
    val playingUri = com.music.spotui.di.SongPlayer.nowPlaying.value.uri
    LaunchedEffect(playingUri) {
        if (!playingUri.startsWith("spotify:track:")) return@LaunchedEffect
        kotlinx.coroutines.delay(2_000) // the song's own loads first
        val st = com.music.spotui.di.Graph.currentSongState
        com.music.spotui.data.api.GeniusMeaning.prefetch(playingUri.substringAfterLast(':'), st.title.value, st.singer.value, geniusLang)
    }
    // A shared link to a list / artist / podcast: its page, over whatever was open.
    val pageLink by com.music.spotui.data.api.InviteLinks.page.collectAsState()
    LaunchedEffect(pageLink) {
        val uri = pageLink ?: return@LaunchedEffect
        com.music.spotui.data.api.InviteLinks.page.value = null
        val id = uri.substringAfterLast(':')
        com.music.spotui.ui.navigation.PlayerSheet.close()
        val route = when (uri.split(':')[1]) {
            "playlist" -> com.music.spotui.ui.navigation.playlistRoute(id)
            "album" -> com.music.spotui.ui.navigation.albumRoute("", "", id)
            "artist" -> com.music.spotui.ui.navigation.artistRoute("artist", id)
            "show", "episode" -> if (com.music.spotui.data.api.Features.PODCASTS) com.music.spotui.ui.navigation.showRoute(id) else null
            else -> null
        }
        if (route != null) {
            runCatching { navController.navigateSingleTop(route) }
        }
    }
    val shareTarget by com.music.spotui.ui.components.SpotifyCode.request.collectAsState()
    shareTarget?.takeIf {
        com.music.spotui.ui.components.SpotifyCode.shouldShowCodeSheet(AppModePref.mode, it.uri)
    }?.let { t ->
        com.music.spotui.ui.components.SpotifyCodeSheet(t) {
            com.music.spotui.ui.components.SpotifyCode.request.value = null
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(
        com.music.spotui.ui.look.LocalReduceMotion provides com.music.spotui.ui.look.rememberReduceMotion(),
    ) {
    val large = com.music.spotui.ui.components.windowSize().large
    val context = androidx.compose.ui.platform.LocalContext.current
    var switcherOpen by androidx.compose.runtime.remember { mutableStateOf(false) }
    var createPlaylistOpen by androidx.compose.runtime.remember { mutableStateOf(false) }
    val shownRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    val fullScreen = shownRoute == Routes.Player.route || shownRoute == Routes.Queue.route
    val hasTrack = com.music.spotui.di.Graph.currentSongState.title.value.isNotBlank()
    LaunchedEffect(fullScreen) {
        if (fullScreen) {
            switcherOpen = false
            createPlaylistOpen = false
        }
    }
    LaunchedEffect(AppModePref.mode) {
        if (AppModePref.mode != AppMode.SPOTIFY) createPlaylistOpen = false
    }
    BackHandler(enabled = switcherOpen) { switcherOpen = false }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
      androidx.compose.foundation.layout.Row(Modifier.fillMaxSize()) {
        if (large) com.music.spotui.ui.navigation.MainNavigationRail(
            navController = navController,
            switcherOpen = switcherOpen,
            onToggleSwitcher = { switcherOpen = !switcherOpen },
            onCreatePlaylist = { createPlaylistOpen = true },
        )
        Scaffold(
            modifier = Modifier.weight(1f),
            bottomBar = {
                MainBottomNavigation(
                    navController = navController,
                    switcherOpen = switcherOpen,
                    onToggleSwitcher = { switcherOpen = !switcherOpen },
                    onCreatePlaylist = { createPlaylistOpen = true },
                )
            }
        ) {
            MyNavHost(
                navHostController = navController,
                modifier = Modifier,
            )
        }
      }
        if (!fullScreen) {
            ModeSwitcherOverlay(
                open = switcherOpen,
                currentMode = AppModePref.mode,
                hasMiniPlayer = hasTrack,
                isLargeRail = large,
                onSelectMode = { mode ->
                    val currentRoute = navController.currentBackStackEntry?.destination?.route
                    AppModePref.set(context, mode)
                    if (shouldFallbackToHomeOnModeChange(currentRoute, mode)) {
                        navController.navigate(Routes.Home.route) {
                            popUpTo(navController.graph.findStartDestination().id) { inclusive = false }
                            launchSingleTop = true
                        }
                    }
                    switcherOpen = false
                },
                onDismiss = { switcherOpen = false },
            )
        }
        if (createPlaylistOpen && AppModePref.mode == AppMode.SPOTIFY && !fullScreen) {
            com.music.spotui.ui.components.SpotifyCreatePlaylistSheet(
                navController = navController,
                onDismiss = { createPlaylistOpen = false },
            )
        }
        // Over the pages and the bottom bar: pulling it down shows them, already in place.
        com.music.spotui.ui.navigation.PlayerOverlay(navController)
        // "Not interested" and its Undo, over the pages and the players.
        com.music.spotui.ui.components.HiddenSongUndo()
        // A sponsor read skipped in a podcast (SponsorBlock), and its Undo.
        com.music.spotui.podcast.SponsorSkipUndo()
        // Floating Double Like capsule over all screens, LazyColumns, MiniPlayer, and Player.
        com.music.spotui.ui.components.DoubleLikeOverlayHost()
    }
    }
}
