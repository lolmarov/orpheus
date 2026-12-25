package com.music.spotui

import android.annotation.SuppressLint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.music.spotui.ui.navigation.navigateLibraryDownloaded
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

    val appContext = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, appContext) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                com.music.spotui.update.AppUpdateManager.onAppResumed(appContext)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        com.music.spotui.update.AppUpdateManager.init(appContext)
        kotlinx.coroutines.delay(1_500L)
        com.music.spotui.update.AppUpdateManager.checkForUpdates(appContext, manual = false)
    }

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
    val playingNow = com.music.spotui.di.Graph.currentSongState.playingState.value
    LaunchedEffect(playingUri, playingNow) {
        if (!playingNow || !playingUri.startsWith("spotify:track:")) return@LaunchedEffect
        if (!app.myspoti.host.android.MyspotiRuntime.isStarted || !app.myspoti.host.android.MyspotiRuntime.api.ready.value) return@LaunchedEffect
        kotlinx.coroutines.delay(2_000) // the song's own loads first
        val st = com.music.spotui.di.Graph.currentSongState
        com.music.spotui.data.api.GeniusMeaning.prefetch(playingUri.substringAfterLast(':'), st.title.value, st.singer.value, geniusLang)
    }
    // A shared link to a list / artist / podcast: its page, over whatever was open.
    val pageLink by com.music.spotui.data.api.InviteLinks.page.collectAsState()
    LaunchedEffect(pageLink) {
        val uri = pageLink ?: return@LaunchedEffect
        com.music.spotui.data.api.InviteLinks.page.value = null
        val route = resolvePageLinkRoute(uri) ?: return@LaunchedEffect
        com.music.spotui.ui.navigation.PlayerSheet.close()
        runCatching { navController.navigateSingleTop(route) }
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
        val updateState by com.music.spotui.update.AppUpdateManager.state.collectAsState()
        val updateSheetVisible by com.music.spotui.update.AppUpdateManager.sheetVisible.collectAsState()
        val justUpdatedRelease by com.music.spotui.update.AppUpdateManager.justUpdatedRelease.collectAsState()
        val whatsNewRelease by com.music.spotui.update.AppUpdateManager.whatsNewSheetRelease.collectAsState()
        val playerSheetOpen = com.music.spotui.ui.navigation.PlayerSheet.open.value
        val activeUpdateRelease = when (val st = updateState) {
            is com.music.spotui.update.UpdateState.Available -> st.release
            is com.music.spotui.update.UpdateState.Downloading -> st.release
            is com.music.spotui.update.UpdateState.Verifying -> st.release
            is com.music.spotui.update.UpdateState.ReadyToInstall -> st.release
            is com.music.spotui.update.UpdateState.NeedsInstallPermission -> st.release
            is com.music.spotui.update.UpdateState.Error -> st.release
            else -> null
        }
        // Unobtrusive Hub offline banner: calm single bar instead of error toast spam.
        val isOnline by com.music.spotui.data.offline.NetworkMonitor.online
        var offlineBannerDismissed by androidx.compose.runtime.remember { mutableStateOf(false) }
        LaunchedEffect(isOnline) {
            if (isOnline) offlineBannerDismissed = false
        }
        val showOfflineBanner = AppModePref.mode == AppMode.HUB &&
            !isOnline &&
            !fullScreen &&
            !playerSheetOpen &&
            shownRoute != Routes.Downloads.route &&
            !(shownRoute == Routes.Library.route && com.music.spotui.data.local.HubLibraryNavigation.downloadedFilterActive) &&
            !offlineBannerDismissed
        val showUpdateReminder by com.music.spotui.update.AppUpdateManager.reminderVisible.collectAsState()
        val showUpdateBannerBase = !showOfflineBanner &&
            !fullScreen &&
            !playerSheetOpen &&
            !updateSheetVisible &&
            (justUpdatedRelease != null || showUpdateReminder)
        val autoHideKey = when {
            updateState is com.music.spotui.update.UpdateState.Downloading -> null
            justUpdatedRelease != null -> "updated:${justUpdatedRelease!!.versionCode}"
            activeUpdateRelease != null -> "avail:${activeUpdateRelease.versionCode}:${updateState::class.simpleName}"
            else -> null
        }
        var autoHiddenBannerKey by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
        LaunchedEffect(showUpdateBannerBase, autoHideKey) {
            if (showUpdateBannerBase && autoHideKey != null && autoHiddenBannerKey != autoHideKey) {
                kotlinx.coroutines.delay(15_000L)
                autoHiddenBannerKey = autoHideKey
                if (justUpdatedRelease != null) {
                    com.music.spotui.update.AppUpdateManager.dismissJustUpdatedBanner(context)
                }
            }
        }
        val showUpdateBanner = showUpdateBannerBase && (autoHideKey == null || autoHiddenBannerKey != autoHideKey)
        AnimatedVisibility(
            visible = showOfflineBanner,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(androidx.compose.ui.graphics.Color(0x9E0C0B12))
                    .border(
                        1.dp,
                        androidx.compose.ui.graphics.Color(0x29FFFFFF),
                        RoundedCornerShape(14.dp),
                    )
                    .clickable { navController.navigateSingleTop(Routes.Downloads.route) }
                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.WifiOff,
                    contentDescription = null,
                    tint = com.music.spotui.ui.theme.OrpheusColors.AccentCoral,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Нет сети · Открыть скачанное →",
                    color = com.music.spotui.ui.theme.OrpheusColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { offlineBannerDismissed = true },
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Скрыть",
                        tint = com.music.spotui.ui.theme.OrpheusColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = showUpdateBanner,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            com.music.spotui.ui.components.AppUpdateBanner(
                state = updateState,
                justUpdatedRelease = justUpdatedRelease,
                showReminder = showUpdateReminder,
                onOpenSheet = { com.music.spotui.update.AppUpdateManager.openUpdateSheet(context) },
                onOpenWhatsNew = { com.music.spotui.update.AppUpdateManager.openWhatsNew(it) },
                onInstallNow = { rel, file -> com.music.spotui.update.AppUpdateManager.installNow(context, rel, file) },
                onDismissReminder = { com.music.spotui.update.AppUpdateManager.snooze(context) },
                onDismissJustUpdated = { com.music.spotui.update.AppUpdateManager.dismissJustUpdatedBanner(context) },
                onDismissBanner = { com.music.spotui.update.AppUpdateManager.dismissBanner(context) },
            )
        }
        if (updateSheetVisible && activeUpdateRelease != null && !fullScreen && !playerSheetOpen) {
            com.music.spotui.ui.components.AppUpdateSheet(
                state = updateState,
                release = activeUpdateRelease,
                onStartDownload = { com.music.spotui.update.AppUpdateManager.startDownload(context, activeUpdateRelease) },
                onCancelDownload = { com.music.spotui.update.AppUpdateManager.cancelDownload() },
                onInstall = {
                    val file = when (val st = updateState) {
                        is com.music.spotui.update.UpdateState.ReadyToInstall -> st.apkFile
                        is com.music.spotui.update.UpdateState.NeedsInstallPermission -> st.apkFile
                        else -> null
                    }
                    if (file != null) {
                        com.music.spotui.update.AppUpdateManager.installNow(context, activeUpdateRelease, file)
                    }
                },
                onOpenInstallSettings = { com.music.spotui.update.AppUpdateManager.openInstallPermissionSettings(context) },
                onSnooze = { com.music.spotui.update.AppUpdateManager.snooze(context) },
                onMinimize = { com.music.spotui.update.AppUpdateManager.closeUpdateSheet(context) },
                onSkip = { com.music.spotui.update.AppUpdateManager.skipCurrentVersion(context) },
                onDismiss = { com.music.spotui.update.AppUpdateManager.closeUpdateSheet(context) },
            )
        }
        whatsNewRelease?.let { rel ->
            com.music.spotui.ui.components.WhatsNewSheet(
                release = rel,
                onDismiss = { com.music.spotui.update.AppUpdateManager.closeWhatsNew() },
            )
        }
        // "Not interested" and its Undo, over the pages and the players.
        com.music.spotui.ui.components.HiddenSongUndo()
        // A sponsor read skipped in a podcast (SponsorBlock), and its Undo.
        com.music.spotui.podcast.SponsorSkipUndo()
        // Floating Double Like capsule over all screens, LazyColumns, MiniPlayer, and Player.
        com.music.spotui.ui.components.DoubleLikeOverlayHost()
    }
    }
}

internal fun resolvePageLinkRoute(
    uri: String,
    podcastsEnabled: Boolean = com.music.spotui.data.api.Features.PODCASTS,
): String? {
    val parts = uri.split(':')
    if (parts.size < 3) return null
    val scheme = parts[0]
    val type = parts.getOrNull(1) ?: return null
    val id = uri.substringAfterLast(':').takeIf { it.isNotBlank() } ?: return null
    if (scheme == "ytmusic") {
        return when (type) {
            "playlist" -> {
                val clean = id.removePrefix("VL")
                if (clean == "LM") Routes.LikedYtm.route
                else com.music.spotui.ui.navigation.playlistRoute("ytmusic:playlist:$clean")
            }
            "album" -> com.music.spotui.ui.navigation.albumRoute("", "", "ytmusic:album:$id")
            "artist" -> com.music.spotui.ui.navigation.artistRoute("artist", "ytmusic:artist:$id")
            else -> null
        }
    }
    return when (type) {
        "playlist" -> com.music.spotui.ui.navigation.playlistRoute(id)
        "album" -> com.music.spotui.ui.navigation.albumRoute("", "", id)
        "artist" -> com.music.spotui.ui.navigation.artistRoute("artist", id)
        "show", "episode" -> if (podcastsEnabled) com.music.spotui.ui.navigation.showRoute(id) else null
        else -> null
    }
}
