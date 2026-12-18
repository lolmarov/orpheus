package com.music.spotui.ui.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import com.music.spotui.ui.theme.AppBackground
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.music.spotui.ui.screens.AlbumByIdScreen
import com.music.spotui.ui.screens.ContextScreen
import com.music.spotui.ui.screens.ArtistReleasesScreen
import com.music.spotui.ui.screens.ArtistScreen
import com.music.spotui.ui.screens.CategoryScreen
import com.music.spotui.ui.screens.HomeScreen
import com.music.spotui.ui.screens.LibraryScreen
import com.music.spotui.ui.screens.ShowScreen
import com.music.spotui.ui.screens.QueueScreen
import com.music.spotui.ui.screens.SearchScreen

@Composable
fun MyNavHost(
    navHostController: NavHostController,
    modifier: Modifier = Modifier,
) {

    val context = LocalContext.current
    val startDestination = Routes.Home.route
    val reduceState = androidx.compose.runtime.rememberUpdatedState(com.music.spotui.ui.look.rememberReduceMotion())

    com.music.spotui.ui.components.ArtistChooserHost()
    NavHost(
        navController = navHostController,
        startDestination = startDestination,
        modifier = modifier,
        enterTransition = { if (reduceState.value) EnterTransition.None else navEnter(initialState, targetState) },
        exitTransition = { if (reduceState.value) ExitTransition.None else navExit(initialState, targetState) },
        popEnterTransition = { if (reduceState.value) EnterTransition.None else navPopEnter(initialState, targetState) },
        popExitTransition = { if (reduceState.value) ExitTransition.None else navPopExit(initialState, targetState) },
    ){
        page(Routes.Home.route){
            ModeHomeScreen(navHostController)
        }
        page(Routes.Explore.route){
            com.music.spotui.ui.screens.ExploreTabScreen(navHostController)
        }
        page(Routes.Samples.route) {
            com.music.spotui.ui.screens.YtmSamplesScreen(navHostController)
        }
        page(
            "${Routes.AllRecs.route}/{service}",
            arguments = listOf(navArgument("service") { defaultValue = "spotify" }),
        ) { entry ->
            val svc = entry.arguments?.getString("service").orEmpty()
            com.music.spotui.ui.screens.AllRecommendationsScreen(navHostController, svc)
        }
        page(Routes.Search.route){
            SearchScreen(navHostController)
        }
        page(Routes.Library.route) {
            LibraryScreen(navHostController)
        }
        // Older links to the player route open the player sheet over the page instead.
        page(Routes.Player.route){
            LaunchedEffect(Unit) {
                navHostController.popBackStack(Routes.Player.route, inclusive = true)
                PlayerSheet.show()
            }
        }

        page(Routes.Queue.route){
            QueueScreen(navHostController)
        }

        page(Routes.LocalFiles.route){
            com.music.spotui.ui.screens.LocalFilesScreen(navHostController)
        }

        // Live Radio (see com.music.spotui.radio): plays through LocalPlayer, as a Local Files song does.
        page(Routes.LiveRadio.route){
            com.music.spotui.radio.ui.LiveRadioScreen(navHostController)
        }

        page(Routes.Downloads.route){
            androidx.compose.runtime.LaunchedEffect(Unit) {
                com.music.spotui.data.local.HubLibraryNavigation.requestDownloadedFilter()
                navHostController.navigate(Routes.Library.route) {
                    popUpTo(Routes.Downloads.route) { inclusive = true }
                    launchSingleTop = true
                }
            }
            Box(Modifier.fillMaxSize().background(com.music.spotui.ui.theme.AppBackground))
        }

        page(Routes.HiddenSongs.route) {
            com.music.spotui.ui.screens.HiddenSongsScreen(navHostController)
        }

        // The local player's equalizer, speed and silence skipping (Settings > Playback, the player's menu).
        page(Routes.Equalizer.route) {
            com.music.spotui.ui.screens.EqualizerScreen(navHostController)
        }

        page(Routes.NewReleases.route) {
            com.music.spotui.ui.screens.NewReleasesScreen(navHostController)
        }

        page(Routes.Episodes.route) {
            if (com.music.spotui.data.api.Features.PODCASTS) {
                com.music.spotui.ui.screens.EpisodesScreen(navHostController)
            } else {
                PodcastDisabledRedirect(navHostController)
            }
        }

        page(Routes.NewEpisodes.route) {
            if (com.music.spotui.data.api.Features.PODCASTS) {
                com.music.spotui.ui.screens.NewEpisodesScreen(navHostController)
            } else {
                PodcastDisabledRedirect(navHostController)
            }
        }

        page(Routes.Recap.route) {
            com.music.spotui.ui.screens.RecapScreen(navHostController)
        }

        page(Routes.Friends.route) {
            com.music.spotui.ui.screens.FriendActivityScreen(navHostController)
        }

        // Spotify's own list for the account (every device), not this phone's counter.
        page(Routes.Recent.route) {
            com.music.spotui.ui.screens.RecentlyPlayedScreen(navHostController)
        }

        // New releases and episodes of what the account follows (the bell on Home).
        page(Routes.WhatsNew.route) {
            com.music.spotui.ui.screens.WhatsNewScreen(navHostController)
        }

        page(Routes.Liked.route){
            ContextScreen(navHostController, type = "liked", id = "")
        }

        page(Routes.LikedYtm.route) {
            ContextScreen(navHostController, type = "liked-ytm", id = "")
        }

        // Settings: sound quality, downloads, data, display, language.
        page(
            "${Routes.Settings.route}?sub={sub}",
            arguments = listOf(navArgument("sub") { defaultValue = "" }),
        ) { entry ->
            val initialSub = entry.arguments?.getString("sub")?.takeIf { it.isNotBlank() }
            com.music.spotui.ui.screens.SettingsScreen(navHostController, initialSub = initialSub)
        }
        page(Routes.SettingsAiApi.route){
            com.music.spotui.ui.screens.SettingsAiApiScreen(onBack = { navHostController.popBackStack() })
        }
        page(
            "${Routes.AiDj.route}?prompt={prompt}",
            arguments = listOf(navArgument("prompt") { defaultValue = "" }),
        ) { entry ->
            val initialPrompt = entry.arguments?.getString("prompt").orEmpty()
            com.music.spotui.ui.screens.AiDjScreen(
                navController = navHostController,
                initialPrompt = initialPrompt,
            )
        }

        // Lossless audio sources and locally installed extensions.
        page(Routes.Extensions.route){
            com.music.spotui.ui.screens.ExtensionsScreen(navHostController)
        }
        page("${Routes.Extension.route}/{id}", arguments = listOf(navArgument("id") { defaultValue = "" })){ entry ->
            com.music.spotui.ui.screens.ExtensionScreen(navHostController, entry.arguments?.getString("id").orEmpty())
        }
        // An extension's own page (webview.page), sandboxed.
        page("extension-page/{id}", arguments = listOf(navArgument("id") { defaultValue = "" })){ entry ->
            com.music.spotui.ui.screens.ExtensionPageScreen(navHostController, entry.arguments?.getString("id").orEmpty())
        }






        page(
            "${Routes.Category.route}/{genre}?title={title}&browseId={browseId}&params={params}&query={query}",
            arguments = listOf(
                navArgument("title") { defaultValue = "" },
                navArgument("browseId") { defaultValue = "" },
                navArgument("params") { defaultValue = "" },
                navArgument("query") { defaultValue = "" },
            ),
        ) { navBackStackEntry ->
            val genre = navBackStackEntry.arguments?.getString("genre").orEmpty()
            val title = navBackStackEntry.arguments?.getString("title").orEmpty()
            val browseId = navBackStackEntry.arguments?.getString("browseId").orEmpty()
            val params = navBackStackEntry.arguments?.getString("params").orEmpty()
            val query = navBackStackEntry.arguments?.getString("query").orEmpty()
            CategoryScreen(
                navController = navHostController,
                genre = genre,
                title = title.ifBlank { genre },
                browseId = browseId,
                params = params,
                query = query,
            )
        }

        page(
            "${Routes.Album.route}/{uString}?artist={artist}&id={albumId}",
            arguments = listOf(
                navArgument("artist") { defaultValue = "" },
                navArgument("albumId") { defaultValue = "" },
            ),
        ) { navBackStackEntry ->

            /* Extracting the id from the route */
            val uId = navBackStackEntry.arguments?.getString("uString")
            val artist = navBackStackEntry.arguments?.getString("artist").orEmpty()
            /* We check if it's not null */
            val albumId = navBackStackEntry.arguments?.getString("albumId").orEmpty()
            uId?.let { name ->
                AlbumByIdScreen(navHostController, name = name, artist = artist, id = albumId)
            }
        }

        page(
            "${Routes.Playlist.route}/{pId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { navBackStackEntry ->
            val pId = navBackStackEntry.arguments?.getString("pId")
            val name = navBackStackEntry.arguments?.getString("name").orEmpty()
            pId?.let { ContextScreen(navHostController, type = "playlist", id = it) }
        }

        page(
            "${Routes.Profile.route}/{uId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { navBackStackEntry ->
            val uId = navBackStackEntry.arguments?.getString("uId")
            val name = navBackStackEntry.arguments?.getString("name").orEmpty()
            uId?.let { com.music.spotui.ui.screens.ProfileScreen(navHostController, userId = it, userName = name) }
        }

        page("$LIKED_BY_ARTIST_ROUTE/{key}") { navBackStackEntry ->
            navBackStackEntry.arguments?.getString("key")?.let { ContextScreen(navHostController, type = "liked-artist", id = it) }
        }

        page(
            "${com.music.spotui.ui.screens.FOLLOW_LIST_ROUTE}/{uId}/{mode}",
        ) { navBackStackEntry ->
            val uId = navBackStackEntry.arguments?.getString("uId")
            val mode = navBackStackEntry.arguments?.getString("mode")
            uId?.let { com.music.spotui.ui.screens.FollowListScreen(navHostController, userId = it, followers = mode == "followers") }
        }

        page(
            "${Routes.Show.route}/{sId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { navBackStackEntry ->
            if (!com.music.spotui.data.api.Features.PODCASTS) {
                PodcastDisabledRedirect(navHostController)
            } else {
                val sId = navBackStackEntry.arguments?.getString("sId")
                val name = navBackStackEntry.arguments?.getString("name").orEmpty()
                sId?.let { ShowScreen(navHostController, showId = it, showName = name) }
            }
        }

        page(
            "${Routes.Episode.route}/{eId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { navBackStackEntry ->
            if (!com.music.spotui.data.api.Features.PODCASTS) {
                PodcastDisabledRedirect(navHostController)
            } else {
                val eId = navBackStackEntry.arguments?.getString("eId")
                val name = navBackStackEntry.arguments?.getString("name").orEmpty()
                eId?.let { com.music.spotui.ui.screens.EpisodeScreen(navHostController, episodeId = it, fallbackName = name) }
            }
        }

        page(
            "${Routes.Folder.route}/{uri}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { navBackStackEntry ->
            val uri = navBackStackEntry.arguments?.getString("uri")
            val name = navBackStackEntry.arguments?.getString("name").orEmpty()
            uri?.let { com.music.spotui.ui.screens.FolderScreen(navHostController, it, name) }
        }

        page("${Routes.LocalPlaylist.route}/{id}") { navBackStackEntry ->
            navBackStackEntry.arguments?.getString("id")?.let { com.music.spotui.ui.screens.LocalPlaylistScreen(navHostController, it) }
        }

        page(
            "${Routes.ArtistReleases.route}/{aString}?id={artistId}",
            arguments = listOf(navArgument("artistId") { defaultValue = "" }),
        ) { navBackStackEntry ->
            val aId = navBackStackEntry.arguments?.getString("aString")
            val artistId = navBackStackEntry.arguments?.getString("artistId").orEmpty()
            aId?.let { ArtistReleasesScreen(navHostController, it, artistId) }
        }

        page(
            "${Routes.Artist.route}/{aString}?id={artistId}",
            arguments = listOf(navArgument("artistId") { defaultValue = "" }),
        ) { navBackStackEntry ->

            /* Extracting the id from the route */
            val aId = navBackStackEntry.arguments?.getString("aString")
            val artistId = navBackStackEntry.arguments?.getString("artistId").orEmpty()
            /* We check if it's not null */
            aId?.let { aid->
                ArtistScreen(navHostController, aid, artistId)
            }
        }
    }
}

private val tabRoutes = setOf(Routes.Home.route, Routes.Explore.route, Routes.Search.route, Routes.Samples.route, Routes.Library.route)
// Full-height sheets over the current page (the official player / queue).
private val sheetRoutes = setOf(Routes.Player.route, Routes.Queue.route)

private fun isTabSwitch(from: NavBackStackEntry, to: NavBackStackEntry) =
    from.destination.route in tabRoutes && to.destination.route in tabRoutes
private fun NavBackStackEntry.isSheet() = destination.route in sheetRoutes

// Material 3 emphasized curves: quick start, long soft landing (and the reverse to leave).
internal val Decelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
internal val Accelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
private const val PAGE_MS = 300
private const val TAB_MS = 150
internal const val SHEET_IN_MS = 340
internal const val SHEET_OUT_MS = 240

// Pages: Material's shared axis with a fade-through. The page leaving fades out over the first
// 90 ms while it moves a step aside; the page coming in moves the same short step and fades in
// over the rest. Two opaque pages sliding across the whole screen (as before) read as a heavy
// block with a hard edge running over the content; a short shift and a fade at the hand-over
// read as the official apps' quick page change. Tabs: the new one fades in, nothing moves.
private const val SHIFT = 0.08f
private const val FADE_OUT_MS = 90
private val Standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)

private fun pageIn(fromRight: Boolean): EnterTransition =
    slideInHorizontally(tween(PAGE_MS, easing = Standard)) { (it * SHIFT).toInt() * if (fromRight) 1 else -1 } +
        fadeIn(tween(PAGE_MS - FADE_OUT_MS, delayMillis = FADE_OUT_MS, easing = Decelerate))

private fun pageOut(toLeft: Boolean): ExitTransition =
    slideOutHorizontally(tween(PAGE_MS, easing = Standard)) { (it * SHIFT).toInt() * if (toLeft) -1 else 1 } +
        fadeOut(tween(FADE_OUT_MS, easing = Accelerate))

private fun navEnter(from: NavBackStackEntry, to: NavBackStackEntry): EnterTransition = when {
    isTabSwitch(from, to) -> fadeIn(tween(TAB_MS, easing = Decelerate))
    to.isSheet() -> slideInVertically(tween(SHEET_IN_MS, easing = Decelerate)) { it }
    else -> pageIn(fromRight = true)
}

private fun navExit(from: NavBackStackEntry, to: NavBackStackEntry): ExitTransition = when {
    isTabSwitch(from, to) -> ExitTransition.None
    // The page stays still under the rising sheet until it covers it.
    to.isSheet() -> fadeOut(tween(durationMillis = 1, delayMillis = SHEET_IN_MS))
    else -> pageOut(toLeft = true)
}

private fun navPopEnter(from: NavBackStackEntry, to: NavBackStackEntry): EnterTransition = when {
    isTabSwitch(from, to) -> fadeIn(tween(TAB_MS, easing = Decelerate))
    from.isSheet() -> EnterTransition.None
    else -> pageIn(fromRight = false)
}

private fun navPopExit(from: NavBackStackEntry, to: NavBackStackEntry): ExitTransition = when {
    isTabSwitch(from, to) -> ExitTransition.None
    from.isSheet() -> slideOutVertically(tween(SHEET_OUT_MS, easing = Accelerate)) { it }
    else -> pageOut(toLeft = false)
}

/** A destination on an opaque background, so sliding pages never show through each other. */
private fun NavGraphBuilder.page(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) = composable(route, arguments = arguments) { entry ->
    val scope = this
    val settled = androidx.compose.runtime.remember {
        androidx.compose.runtime.derivedStateOf {
            scope.transition.currentState == scope.transition.targetState
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalPageSettled provides settled,
    ) {
        // Large windows: detail pages (album, playlist, artist, settings…) keep a readable width,
        // centred, instead of rows 2000 px wide; the tab pages and grids use the whole width
        // (more columns). The inner box is always there, so a resize never rebuilds the page.
        val capped = com.music.spotui.ui.components.windowSize().large &&
            entry.destination.route?.substringBefore('/')?.substringBefore('?') !in FullWidthRoutes
        Box(Modifier.fillMaxSize().background(AppBackground)) {
            Box(
                Modifier.fillMaxHeight().then(
                    if (capped) Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally)
                        .widthIn(max = com.music.spotui.ui.components.WindowSize.MaxPageWidth)
                    else Modifier.fillMaxWidth()
                )
            ) { scope.content(entry) }
        }
    }
}

/** Pages that use a large window's whole width (grids, the tabs' own pages, the player). */
private val FullWidthRoutes = setOf(
    Routes.Home.route, Routes.Explore.route, Routes.Search.route, Routes.Samples.route, Routes.Library.route, Routes.Player.route, Routes.Queue.route,
    Routes.Category.route, Routes.NewReleases.route,
)

/**
 * false while this page is sliding in or out. Heavy views (video players, surfaces)
 * wait for it: built in the first frame, they stalled it and the motion jumped.
 */
val LocalPageSettled = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.State<Boolean>> {
    androidx.compose.runtime.mutableStateOf(true)
}

@Composable
private fun PodcastDisabledRedirect(navController: NavHostController) {
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        android.widget.Toast.makeText(context, "Подкасты временно отключены", android.widget.Toast.LENGTH_SHORT).show()
        navController.popBackStack()
    }
    Box(Modifier.fillMaxSize().background(AppBackground))
}
