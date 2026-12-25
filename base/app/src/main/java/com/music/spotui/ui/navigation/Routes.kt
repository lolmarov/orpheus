package com.music.spotui.ui.navigation

import androidx.annotation.DrawableRes
import androidx.navigation.NavGraph.Companion.findStartDestination
import app.myspoti.engine.R

sealed class Routes(
    @DrawableRes val icon : Int = 0,
    val label : String,
    val route : String,
    /** Official label (per system language) for the bottom navigation, 0 = none. */
    @androidx.annotation.StringRes val labelRes: Int = 0,
) {
    object Home : Routes(icon = R.drawable.ic_home_filled, label = "Home", route = "home", labelRes = R.string.navigationbar_musicappitems_home_title)
    object Explore : Routes(icon = R.drawable.ic_explore_grid, label = "Explore", route = "explore", labelRes = R.string.nav_explore)
    object Samples : Routes(icon = R.drawable.ic_nav_samples, label = "Samples", route = "samples", labelRes = R.string.nav_samples)
    object Search : Routes(icon = R.drawable.ic_search_big, label = "Search", route = "search", labelRes = R.string.navigationbar_musicappitems_search_title)
    object Library : Routes(icon = R.drawable.ic_library_big, label = "Library", route = "library", labelRes = R.string.navigationbar_musicappitems_yourlibrary_title)
    object Album : Routes(0, "Album", "album")
    object Player : Routes(0, "Player", "player")
    object Artist : Routes(0, "Artist", "artist")
    object ArtistReleases : Routes(0, "ArtistReleases", "artistreleases")
    object Playlist : Routes(0, "Playlist", "playlist")
    object Show : Routes(0, "Show", "show")
    object Episode : Routes(0, "Episode", "episode")
    object Queue : Routes(0, "Queue", "queue")
    object Liked : Routes(0, "Liked", "liked")
    object LikedYtm : Routes(0, "LikedYtm", "liked-ytm")
    object AllRecs : Routes(0, "AllRecs", "allrecs")
    object LocalFiles : Routes(0, "LocalFiles", "localfiles")
    /** Live Radio (radio/ module): search radio-browser.info, favorites, playback. */
    object LiveRadio : Routes(0, "LiveRadio", "liveradio")
    object Downloads : Routes(0, "Downloads", "downloads")
    object HiddenSongs : Routes(0, "HiddenSongs", "hiddensongs")
    object Equalizer : Routes(0, "Equalizer", "equalizer")
    object Folder : Routes(0, "Folder", "folder")
    object LocalPlaylist : Routes(0, "LocalPlaylist", "localplaylist")
    object Category : Routes(0, "Category", "category")
    object NewReleases : Routes(0, "NewReleases", "newreleases")
    object Episodes : Routes(0, "Episodes", "episodes")
    object NewEpisodes : Routes(0, "NewEpisodes", "newepisodes")
    object Recap : Routes(0, "Recap", "recap")
    object Recent : Routes(0, "Recent", "recent")
    /** The "What's New" feed behind the bell on Home. */
    object WhatsNew : Routes(0, "WhatsNew", "whatsnew")
    object Friends : Routes(icon = R.drawable.ic_friends_big, label = "Amis", route = "friends", labelRes = R.string.friends_tab)
    object Settings : Routes(0, "Settings", "settings")
    object SettingsAiApi : Routes(0, "SettingsAiApi", "settings-ai-api")
    object AiDj : Routes(0, "AiDj", "aidj")
    object Extensions : Routes(0, "Extensions", "extensions")
    object Extension : Routes(0, "Extension", "extension")
    object Profile : Routes(0, "Profile", "profile")
}

/** A Spotify user's profile, by user id (the part after spotify:user:). */
fun profileRoute(userId: String, name: String = ""): String =
    "${Routes.Profile.route}/${android.net.Uri.encode(userId)}?name=${android.net.Uri.encode(name)}"

/** Builds a Browse-category route carrying the search genre/URI, display title, and optional YTM browse args. */
fun categoryRoute(
    genre: String,
    title: String,
    browseId: String = "",
    params: String = "",
    query: String = "",
): String {
    val safeGenre = genre.ifBlank { title.ifBlank { "mood" } }
    val base = "${Routes.Category.route}/${android.net.Uri.encode(safeGenre)}?title=${android.net.Uri.encode(title)}"
    val extra = buildString {
        if (browseId.isNotBlank()) append("&browseId=${android.net.Uri.encode(browseId)}")
        if (params.isNotBlank()) append("&params=${android.net.Uri.encode(params)}")
        if (query.isNotBlank()) append("&query=${android.net.Uri.encode(query)}")
    }
    return base + extra
}

fun categoryRoute(mood: com.music.spotui.data.repository.MoodItem): String = categoryRoute(
    genre = mood.spotifyCategoryUri?.takeIf { it.isNotBlank() } ?: mood.title,
    title = mood.title,
    browseId = mood.browseId.orEmpty(),
    params = mood.params.orEmpty(),
    query = mood.query,
)

/** An artist's liked songs, their own page (see Api.getLikedByArtistPage). */
const val LIKED_BY_ARTIST_ROUTE = "liked_by_artist"
fun likedByArtistRoute(artistId: String, artistName: String): String =
    "$LIKED_BY_ARTIST_ROUTE/${android.net.Uri.encode("$artistId|$artistName")}"

/** Builds a playlist route carrying the Spotify playlist id (and a display name). */
fun playlistRoute(id: String, name: String = ""): String =
    "${Routes.Playlist.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/** A Spotify library folder, by its full uri (and name for the header). */
fun folderRoute(uri: String, name: String): String =
    "${Routes.Folder.route}/${android.net.Uri.encode(uri)}?name=${android.net.Uri.encode(name)}"

/** A playlist kept on this phone (LocalPlaylists id). */
fun localPlaylistRoute(id: String): String = "${Routes.LocalPlaylist.route}/${android.net.Uri.encode(id)}"

fun allRecsRoute(service: String): String =
    "${Routes.AllRecs.route}/${android.net.Uri.encode(service)}"

/** Builds a podcast-show route carrying the Spotify show id (and a display name). */
fun showRoute(id: String, name: String = ""): String =
    "${Routes.Show.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/** A podcast episode (or a book chapter), by raw Spotify id. */
fun episodeRoute(id: String, name: String = ""): String =
    "${Routes.Episode.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/**
 * Builds an artist route. When the exact Spotify artist id is known it is
 * carried along so the artist page opens the exact artist instead of
 * re-resolving the name via a fuzzy search ("RAM" must not open "Rammstein").
 */
fun artistRoute(name: String, id: String = ""): String {
    val base = "${Routes.Artist.route}/${android.net.Uri.encode(name)}"
    return if (id.isBlank()) base
    else "$base?id=${android.net.Uri.encode(id)}"
}

/**
 * Builds an album route, optionally carrying the artist so same-named albums by
 * different artists resolve to the right one. The artist value is URL-encoded.
 */
fun albumRoute(name: String, artist: String = "", id: String = ""): String =
    "${Routes.Album.route}/${android.net.Uri.encode(name.ifBlank { "album" })}" +
        "?artist=${android.net.Uri.encode(artist)}&id=${android.net.Uri.encode(id)}"

/** Builds the AI DJ screen route with an optional prefilled prompt (never auto-starts playback). */
fun aiDjRoute(prompt: String = ""): String =
    if (prompt.isBlank()) Routes.AiDj.route
    else "${Routes.AiDj.route}?prompt=${android.net.Uri.encode(prompt.trim())}"

/**
 * Opens a page from outside the page's own UI (a shared link): a second link to the page already
 * on top reuses it instead of stacking a duplicate.
 */
fun androidx.navigation.NavController.navigateSingleTop(route: String) =
    navigate(route) { launchSingleTop = true }

/**
 * Shared top-level tab navigation used by both the bottom navigation bar/rail and cross-tab
 * jumps (such as "Найти в Spotify" / "Найти клип / открыть в YT Music" from [SongOptionsSheet]).
 *
 * Always pops up to the graph's start destination so one top-level tab is never stacked on top of
 * another (preventing Search from being saved or restored over Library).
 */
fun androidx.navigation.NavController.navigateTopLevelTab(
    route: String,
    saveState: Boolean = true,
    restoreState: Boolean = route != Routes.Home.route,
) {
    val startId = graph.findStartDestination().id
    navigate(route) {
        popUpTo(startId) { this.saveState = saveState }
        launchSingleTop = true
        this.restoreState = restoreState
    }
}

/**
 * Derives the visually highlighted bottom-bar tab strictly from the actual NavHost destination
 * (and, while on a subpage, the nearest top-level tab on the back stack), avoiding drift from
 * shadow mutable tab state.
 */
fun resolveSelectedTabRoute(
    currentRoute: String?,
    modeRoutes: Set<String>,
    backStackRoutes: List<String> = emptyList(),
): String {
    if (currentRoute != null && currentRoute in modeRoutes) return currentRoute
    for (i in backStackRoutes.lastIndex downTo 0) {
        val candidate = backStackRoutes[i]
        if (candidate in modeRoutes) return candidate
    }
    return Routes.Home.route
}

fun androidx.navigation.NavController.navigateLibraryDownloaded() {
    com.music.spotui.data.local.HubLibraryNavigation.requestDownloadedFilter()
    navigateTopLevelTab(Routes.Library.route)
}
