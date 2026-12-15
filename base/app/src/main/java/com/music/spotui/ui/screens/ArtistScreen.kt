package com.music.spotui.ui.screens

import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.components.secondaryClick
import com.music.spotui.ui.components.widePressable
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted

import com.music.spotui.ui.components.SkeletonKind
import com.music.spotui.ui.components.pressable
import androidx.compose.ui.res.stringResource

import androidx.compose.material.icons.filled.Check
import kotlinx.coroutines.flow.first
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import android.annotation.SuppressLint
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.myspoti.api.best
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmSearchFilter
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.di.YtmPlayback
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.components.LookSheet
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.theme.OrpheusHubColors
import com.music.spotui.ui.theme.OrpheusHubRadii
import com.music.spotui.ui.theme.OrpheusHubSpacing
import com.music.spotui.ui.theme.OrpheusHubTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import app.myspoti.engine.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.viewmodel.ArtistViewModel

private val SpotifyGreen: Color get() = com.music.spotui.ui.theme.AppAccent

private fun grouped(n: Long): String =
    "%,d".format(n)

internal data class ArtistActionCapabilities(
    val canFollowSpotify: Boolean,
    val canShowSpotifyTopBadge: Boolean,
    val canUseYtmSubscribeStatus: Boolean,
    val canLoadYtmLikedTracks: Boolean,
) {
    companion object {
        fun resolve(
            isYtm: Boolean,
            spotifyConnected: Boolean,
            ytmConnected: Boolean,
        ): ArtistActionCapabilities = ArtistActionCapabilities(
            canFollowSpotify = !isYtm && spotifyConnected,
            canShowSpotifyTopBadge = !isYtm && spotifyConnected,
            canUseYtmSubscribeStatus = isYtm && ytmConnected,
            canLoadYtmLikedTracks = ytmConnected,
        )
    }
}

internal data class HubArtistReleaseRow(
    val key: String,
    val title: String,
    val releaseDate: String,
    val coverUri: String,
    val primaryAlbum: AlbumsModel,
    val services: Set<ServiceSource>,
    val subtitle: String,
)

internal data class HubArtistClipRow(
    val clip: VideoClipItem,
    val badgeSubtitle: String,
)

private fun normalizeArtistText(raw: String): String =
    raw.trim()
        .lowercase()
        .replace('ё', 'е')
        .replace(Regex("[\\p{Punct}&&[^&+]]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

private fun normalizeReleaseTitle(raw: String): String =
    raw.trim()
        .lowercase()
        .replace('ё', 'е')
        .replace(Regex("\\((deluxe|remaster(ed)?|expanded|explicit|clean|bonus|anniversary|edition|version|single|ep)[^)]*\\)"), "")
        .replace(Regex("\\[(deluxe|remaster(ed)?|expanded|explicit|clean|bonus|anniversary|edition|version)[^\\]]*\\]"), "")
        .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

private fun releaseKindBucket(type: String): String = when (type.trim().uppercase()) {
    "SINGLE", "EP" -> "SINGLE"
    "COMPILATION" -> "COMPILATION"
    else -> "ALBUM"
}

private fun releaseKindLabelRu(type: String): String = when (type.trim().uppercase()) {
    "SINGLE" -> "Сингл"
    "EP" -> "EP"
    "COMPILATION" -> "Сборник"
    else -> "Альбом"
}

private fun sortableReleaseDate(raw: String): String {
    val clean = raw.trim().take(10)
    return when {
        clean.length >= 10 && clean[4] == '-' && clean[7] == '-' -> clean
        clean.length >= 7 && clean[4] == '-' -> "$clean-00"
        clean.length >= 4 && clean.take(4).all { it.isDigit() } -> "${clean.take(4)}-00-00"
        else -> ""
    }
}

private fun pickMoreSpecificDate(a: String, b: String): String {
    val sa = sortableReleaseDate(a)
    val sb = sortableReleaseDate(b)
    return when {
        a.length > b.length && sa >= sb.take(4) -> a
        b.length > a.length && sb >= sa.take(4) -> b
        sa >= sb -> a.ifBlank { b }
        else -> b.ifBlank { a }
    }
}

/**
 * Guards against merging homonym artists across Spotify and YT Music:
 * requires exact normalized artist name match AND at least one overlapping release or track title.
 */
internal fun isLikelySameArtist(
    primaryName: String,
    primaryReleases: List<AlbumsModel>,
    primaryTrackTitles: List<String>,
    candidateName: String,
    candidateReleases: List<AlbumsModel>,
    candidateTrackTitles: List<String>,
): Boolean {
    val n1 = normalizeArtistText(primaryName)
    val n2 = normalizeArtistText(candidateName)
    if (n1.isBlank() || n1 != n2) return false

    val primaryRelKeys = primaryReleases.mapNotNull { normalizeReleaseTitle(it.name).ifBlank { null } }.toSet()
    val candRelKeys = candidateReleases.mapNotNull { normalizeReleaseTitle(it.name).ifBlank { null } }.toSet()
    if (primaryRelKeys.isNotEmpty() && candRelKeys.isNotEmpty() && primaryRelKeys.any { it in candRelKeys }) {
        return true
    }

    val primaryTrackKeys = primaryTrackTitles.mapNotNull { normalizeReleaseTitle(it).ifBlank { null } }.toSet()
    val candTrackKeys = candidateTrackTitles.mapNotNull { normalizeReleaseTitle(it).ifBlank { null } }.toSet()
    return primaryTrackKeys.isNotEmpty() && candTrackKeys.isNotEmpty() && primaryTrackKeys.any { it in candTrackKeys }
}

/**
 * Merges Spotify & YT Music artist releases into single unified rows sorted by actual release date
 * descending (newest first), without exposing a version picker and without merging homonym artists.
 */
internal fun mergeAndSortArtistReleases(
    spotifyReleases: List<AlbumsModel>,
    ytmReleases: List<AlbumsModel>,
    sameArtistConfirmed: Boolean,
    primaryService: ServiceSource,
): List<HubArtistReleaseRow> {
    val spList = if (primaryService == ServiceSource.SPOTIFY || sameArtistConfirmed) spotifyReleases else emptyList()
    val ytList = if (primaryService == ServiceSource.YTM || sameArtistConfirmed) ytmReleases else emptyList()

    data class Acc(
        var primaryAlbum: AlbumsModel,
        var title: String,
        var releaseDate: String,
        var coverUri: String,
        var type: String,
        val services: MutableSet<ServiceSource>,
    )

    val orderedSources = if (primaryService == ServiceSource.SPOTIFY) {
        listOf(ServiceSource.SPOTIFY to spList, ServiceSource.YTM to ytList)
    } else {
        listOf(ServiceSource.YTM to ytList, ServiceSource.SPOTIFY to spList)
    }

    val merged = ArrayList<Acc>()
    for ((svc, list) in orderedSources) {
        for (album in list) {
            if (album.name.isBlank()) continue
            val normTitle = normalizeReleaseTitle(album.name)
            val kindBucket = releaseKindBucket(album.type)
            val yearInt = album.year.toIntOrNull()

            val existing = merged.firstOrNull { acc ->
                val sameTitle = normalizeReleaseTitle(acc.title) == normTitle && normTitle.isNotBlank()
                val sameKind = releaseKindBucket(acc.type) == kindBucket
                val accYear = acc.releaseDate.take(4).toIntOrNull()
                val compatibleYear = yearInt == null || accYear == null || abs(yearInt - accYear) <= 1
                sameTitle && sameKind && compatibleYear
            }

            if (existing == null) {
                merged += Acc(
                    primaryAlbum = album,
                    title = album.name.trim(),
                    releaseDate = album.time.trim(),
                    coverUri = album.coverUri,
                    type = album.type.ifBlank { "album" },
                    services = linkedSetOf(svc),
                )
            } else {
                existing.services += svc
                existing.releaseDate = pickMoreSpecificDate(existing.releaseDate, album.time.trim())
                if (existing.coverUri.isBlank() && album.coverUri.isNotBlank()) {
                    existing.coverUri = album.coverUri
                }
                if (existing.type.isBlank() && album.type.isNotBlank()) {
                    existing.type = album.type
                }
            }
        }
    }

    return merged
        .sortedWith(
            compareByDescending<Acc> { sortableReleaseDate(it.releaseDate) }
                .thenBy { it.title.lowercase() },
        )
        .mapIndexed { idx, acc ->
            val kindRu = releaseKindLabelRu(acc.type)
            val svcLabel = when {
                ServiceSource.SPOTIFY in acc.services && ServiceSource.YTM in acc.services -> "Spotify и YT Music"
                ServiceSource.SPOTIFY in acc.services -> "Spotify"
                else -> "YT Music"
            }
            HubArtistReleaseRow(
                key = "hub-rel-$idx-${acc.primaryAlbum.spotifyId.ifBlank { acc.title }}",
                title = acc.title,
                releaseDate = acc.releaseDate,
                coverUri = acc.coverUri,
                primaryAlbum = acc.primaryAlbum,
                services = acc.services.toSet(),
                subtitle = "$kindRu · $svcLabel",
            )
        }
}

internal fun filterYtmLikedTracksByArtist(
    likedTracks: List<SongsModel>,
    artistName: String,
): List<SongsModel> {
    val target = normalizeArtistText(artistName)
    if (target.isBlank()) return emptyList()
    return likedTracks.filter { song ->
        song.singer.split(",", "&", "•", "·")
            .map(::normalizeArtistText)
            .any { it == target }
    }
}

internal fun filterArtistClips(
    artistName: String,
    rawVideos: List<VideoClipItem>,
): List<HubArtistClipRow> {
    val target = normalizeArtistText(artistName)
    if (target.isBlank()) return emptyList()
    val seen = HashSet<String>()
    val out = ArrayList<HubArtistClipRow>()
    for (v in rawVideos) {
        if (v.videoId.isBlank() || !seen.add(v.videoId)) continue
        val normTitle = normalizeArtistText(v.title)
        val normSub = normalizeArtistText(v.subtitle)
        val matchesArtist = normSub.contains(target) || normTitle.contains(target)
        if (!matchesArtist) continue

        val lower = "${v.title} ${v.subtitle}".lowercase().replace('ё', 'е')
        val badge = when {
            listOf("live", "концерт", "выступлен", "session", "festival", "фестивал", "coachella", "tiny desk", "kexp", "acoustic live")
                .any { lower.contains(it) } -> "YT Music · Выступление"
            listOf("official video", "official music video", "music video", "официальный клип", "клип", "official mv", "m/v")
                .any { lower.contains(it) } -> "YT Music · Официальный клип"
            else -> "YT Music · Клип"
        }
        out += HubArtistClipRow(clip = v, badgeSubtitle = badge)
    }
    return out
}

@Composable
fun ArtistScreen(navController: NavController, artistName: String, artistId: String = "") {
    val artistViewModel: ArtistViewModel = viewModel()
    val overview by artistViewModel.overview.collectAsState()

    LaunchedEffect(artistName, artistId) { artistViewModel.loadArtistOverview(artistName, artistId) }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(AppBackground.toArgb()))
    ) {
        // The page fades in over its placeholder instead of replacing it in one frame.
        com.music.spotui.ui.components.LoadedFade(overview is Response.Loading) { loading ->
        if (loading) Loader(SkeletonKind.Header)
        else when (val state = overview) {
            is Response.Loading -> Loader(SkeletonKind.Header)
            is Response.Error -> androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().statusBarsPadding()) {
                androidx.compose.material3.Icon(
                    androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack,
                    stringResource(R.string.accessibility_navigate_back), tint = AppText,
                    modifier = Modifier.pressable(0.96f) { navController.navigateUp() }.padding(16.dp).size(26.dp),
                )
                com.music.spotui.ui.components.ErrorRetry(stringResource(R.string.page_load_failed)) {
                    artistViewModel.loadArtistOverview(artistName, artistId)
                }
            }
            is Response.Success -> ArtistOverviewContent(
                navController, artistViewModel, state.data, artistName,
            )
        }
        }
    }
}

@SuppressLint("DefaultLocale")
@OptIn(ExperimentalGlideComposeApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ArtistOverviewContent(
    navController: NavController,
    artistViewModel: ArtistViewModel,
    overview: ArtistOverviewModel,
    artistName: String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isHubMode = AppModePref.mode == AppMode.HUB
    val pageBg = if (isHubMode) OrpheusHubColors.Background else Color(AppBackground.toArgb())
    val surfaceBg = if (isHubMode) OrpheusHubColors.Surface else AppText.copy(alpha = 0.06f)
    val collapsedBarBg = if (isHubMode) OrpheusHubColors.Surface else tone(0xFF2A2A2A)
    val primaryAccent = if (isHubMode) OrpheusHubColors.Coral else SpotifyGreen
    val primaryText = if (isHubMode) OrpheusHubColors.TextPrimary else AppText
    val secondaryText = if (isHubMode) OrpheusHubColors.TextSecondary else AppMuted
    val playIconTint = if (isHubMode) Color(0xFF200913) else Color.Black

    val tracks = overview.topTracks
    val displayName = overview.name.ifBlank { artistName }

    var menuSong by remember { mutableStateOf<com.music.spotui.data.entity.SongsModel?>(null) }
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    // B27: the ⋮ of the action row below used to do nothing (no clickable at all); it now
    // opens the artist's own menu.
    var showArtistMenu by remember { mutableStateOf(false) }
    if (showArtistMenu) com.music.spotui.ui.components.ArtistOptionsSheet(
        artistId = overview.id,
        artistName = displayName,
        artistImage = overview.avatarImage.ifBlank { overview.headerImage },
        onDismiss = { showArtistMenu = false },
    )

    val isYtm = overview.id.startsWith("ytmusic:")
    val accountStatus by com.music.spotui.data.repository.AccountRepository.status.collectAsState()
    val spotifyConnected = accountStatus.spotifyConnected
    val ytmConnected = accountStatus.ytmConnected
    val caps = remember(isYtm, spotifyConnected, ytmConnected) {
        ArtistActionCapabilities.resolve(
            isYtm = isYtm,
            spotifyConnected = spotifyConnected,
            ytmConnected = ytmConnected,
        )
    }
    val artistContextUri = if (isYtm) overview.id else "spotify:artist:${overview.id}"

    // Follow + liked tracks (Spotify library AND YTM library in Hub).
    var following by remember(overview.id) { mutableStateOf(false) }
    var ytmSubscribed by remember(overview.id) { mutableStateOf<Boolean?>(null) }
    var saved by remember(overview.id) { mutableStateOf<Set<String>>(emptySet()) }
    var ytmSavedIds by remember(overview.id) { mutableStateOf<Set<String>>(emptySet()) }
    var showAllPopular by remember { mutableStateOf(false) }
    var likedByArtist by remember(overview.id) { mutableStateOf<List<SongsModel>>(emptyList()) }
    var showYtmLikedSheet by remember { mutableStateOf(false) }

    // Cross-service release enrichment & official clips for Hub mode
    var secondaryServiceReleases by remember(overview.id) { mutableStateOf<List<AlbumsModel>>(emptyList()) }
    var secondarySameArtistConfirmed by remember(overview.id) { mutableStateOf(false) }
    var artistClips by remember(overview.id) { mutableStateOf<List<HubArtistClipRow>>(emptyList()) }

    LaunchedEffect(overview.id, spotifyConnected) {
        if (!caps.canFollowSpotify) return@LaunchedEffect
        val uris = tracks.map { "spotify:track:${it.song.spotifyTrackId}" } + "spotify:artist:${overview.id}"
        val res = SongPlayer.libraryContains(uris)
        saved = res
        following = "spotify:artist:${overview.id}" in res
    }

    LaunchedEffect(overview.id, ytmConnected, isYtm) {
        if (!caps.canUseYtmSubscribeStatus) return@LaunchedEffect
        val artists = withContext(Dispatchers.IO) {
            runCatching { YtmSessionManager.library.artists() }.getOrDefault(emptyList())
        }
        val normName = normalizeArtistText(displayName)
        ytmSubscribed = artists.any { a ->
            a.uri == overview.id || (normName.isNotBlank() && normalizeArtistText(a.name) == normName)
        }
    }

    LaunchedEffect(overview.id, spotifyConnected, ytmConnected, isYtm, isHubMode) {
        val spLiked = if (!isYtm && spotifyConnected) {
            val all = com.music.spotui.data.api.Api.LikedCache.tracks
                ?: run { kotlinx.coroutines.delay(500); com.music.spotui.data.api.Api.LikedCache.loadOnce().await() }
                ?: emptyList()
            all.filter { s ->
                if (s.artistIds.isNotEmpty()) overview.id in s.artistIds
                else displayName.isNotBlank() && s.singer.split(", ").any { it.equals(displayName, ignoreCase = true) }
            }
        } else {
            emptyList()
        }

        val ytLiked = if (caps.canLoadYtmLikedTracks && (isYtm || isHubMode)) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val page = YtmSessionManager.library.likedTracks(0, 150).items
                    val mapped = page.map { t ->
                        val vid = t.uri.substringAfterLast(':')
                        val trackUri = "ytmusic:track:$vid"
                        SongsModel(
                            id = "ytm:$vid".hashCode() and 0x7fffffff,
                            title = t.name,
                            album = t.album?.name.orEmpty(),
                            singer = t.artists.joinToString(", ") { it.name },
                            coverUri = app.myspoti.api.resolveYtmCoverUri(t.images.best(200)?.url.orEmpty(), trackUri),
                            url = trackUri,
                            spotifyTrackId = "",
                            explicit = t.explicit,
                            durationMs = t.durationMs.toInt(),
                        )
                    }
                    ytmSavedIds = mapped.map { it.url }.toSet()
                    filterYtmLikedTracksByArtist(mapped, displayName)
                }.getOrDefault(emptyList())
            }
        } else {
            emptyList()
        }

        likedByArtist = (spLiked + ytLiked).distinctBy {
            normalizeReleaseTitle(it.title).ifBlank { it.url }
        }
    }

    // Hub-only cross-service release merge (with homonym protection) + official YTM clips.
    LaunchedEffect(overview.id, isHubMode, spotifyConnected, ytmConnected) {
        if (!isHubMode || displayName.isBlank()) return@LaunchedEffect
        if (ytmConnected) {
            launch(Dispatchers.IO) {
                val bundle = runCatching {
                    YtmSessionManager.metadata.searchAll(
                        query = "$displayName official video",
                        limit = 10,
                        filter = YtmSearchFilter.VIDEOS,
                    )
                }.getOrNull()
                if (bundle != null) {
                    val raw = bundle.videos.map { v ->
                        VideoClipItem(
                            videoId = v.videoId,
                            title = v.title,
                            subtitle = v.subtitle,
                            thumbnailUrl = v.thumbnailUrl,
                            durationText = v.durationText.orEmpty(),
                            service = ServiceSource.YTM,
                        )
                    }
                    artistClips = filterArtistClips(displayName, raw).take(8)
                }
            }
        }

        // Cross-service release lookup (only when BOTH services are connected)
        if (!isYtm && ytmConnected) {
            launch(Dispatchers.IO) {
                val candidate = runCatching {
                    val hits = YtmSessionManager.metadata.artists(displayName, 0, 5).items
                    hits.firstOrNull { normalizeArtistText(it.name) == normalizeArtistText(displayName) }
                }.getOrNull() ?: return@launch
                val ytPage = runCatching { YtmSessionManager.metadata.artistPage(candidate.uri) }.getOrNull()
                    ?: return@launch
                val ytAlbums = ytPage.popularReleases.mapIndexed { idx, a ->
                    AlbumsModel(
                        id = idx,
                        artists = a.artists.joinToString(", ") { it.name }.ifBlank { displayName },
                        coverUri = app.myspoti.api.resolveYtmCoverUri(a.images.best(240)?.url.orEmpty(), a.uri),
                        name = a.name,
                        time = a.releaseDate.orEmpty(),
                        type = a.type,
                        spotifyId = a.uri,
                    )
                }
                val same = isLikelySameArtist(
                    primaryName = displayName,
                    primaryReleases = overview.popularReleases,
                    primaryTrackTitles = tracks.map { it.song.title },
                    candidateName = ytPage.artist.name,
                    candidateReleases = ytAlbums,
                    candidateTrackTitles = ytPage.topTracks.map { it.track.name },
                )
                secondarySameArtistConfirmed = same
                secondaryServiceReleases = if (same) ytAlbums else emptyList()
            }
        } else if (isYtm && spotifyConnected && MyspotiRuntime.api.ready.value) {
            launch(Dispatchers.IO) {
                val candidate = runCatching {
                    val hits = MyspotiRuntime.api.search.artists(displayName, limit = 5).items
                    hits.firstOrNull { normalizeArtistText(it.name) == normalizeArtistText(displayName) }
                }.getOrNull() ?: return@launch
                val spPage = runCatching { MyspotiRuntime.api.catalog.artistPage(candidate.uri) }.getOrNull()
                    ?: return@launch
                val spAlbums = spPage.popularReleases.mapIndexed { idx, a ->
                    AlbumsModel(
                        id = idx,
                        artists = a.artists.joinToString(", ") { it.name }.ifBlank { displayName },
                        coverUri = a.images.best(240)?.url.orEmpty(),
                        name = a.name,
                        time = a.releaseDate.orEmpty(),
                        type = a.type,
                        spotifyId = a.uri.substringAfterLast(':'),
                    )
                }
                val same = isLikelySameArtist(
                    primaryName = displayName,
                    primaryReleases = overview.popularReleases,
                    primaryTrackTitles = tracks.map { it.song.title },
                    candidateName = spPage.artist.name,
                    candidateReleases = spAlbums,
                    candidateTrackTitles = spPage.topTracks.map { it.track.name },
                )
                secondarySameArtistConfirmed = same
                secondaryServiceReleases = if (same) spAlbums else emptyList()
            }
        }
    }

    val hubMergedReleases = remember(overview.popularReleases, secondaryServiceReleases, secondarySameArtistConfirmed, isYtm) {
        mergeAndSortArtistReleases(
            spotifyReleases = if (isYtm) secondaryServiceReleases else overview.popularReleases,
            ytmReleases = if (isYtm) overview.popularReleases else secondaryServiceReleases,
            sameArtistConfirmed = secondarySameArtistConfirmed,
            primaryService = if (isYtm) ServiceSource.YTM else ServiceSource.SPOTIFY,
        )
    }

    val np by SongPlayer.nowPlaying
    val isThisArtist = np.contextUri == artistContextUri
    val playingNow = artistViewModel.currentSongPlayingState.value
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    fun playTrackAt(index: Int) {
        if (index !in tracks.indices) return
        val songs = tracks.map { it.song }
        val s = songs[index]
        if (isYtm || s.url.startsWith("ytmusic:")) {
            YtmPlayback.playYtmSongs(songs, index, displayName, artistContextUri)
            return
        }
        artistViewModel.updateQueue(songs)
        SongPlayer.playSong(s.url, context, songs = songs)
        artistViewModel.updateSongState(s.coverUri, s.title, s.singer, true, s.id, index)
    }

    if (showYtmLikedSheet && likedByArtist.isNotEmpty()) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        LookSheet(
            onDismissRequest = { showYtmLikedSheet = false },
            sheetState = sheetState,
            containerColor = if (isHubMode) OrpheusHubColors.Surface else tone(0xFF282828),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "Любимые треки · $displayName",
                    color = primaryText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
                likedByArtist.forEachIndexed { idx, song ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OrpheusHubSpacing.MinTouchTarget)
                            .clickable {
                                showYtmLikedSheet = false
                                if (song.url.startsWith("ytmusic:")) {
                                    YtmPlayback.playYtmSongs(likedByArtist.filter { it.url.startsWith("ytmusic:") }, 0, displayName, artistContextUri)
                                } else {
                                    val spSongs = likedByArtist.filterNot { it.url.startsWith("ytmusic:") }
                                    artistViewModel.updateQueue(spSongs)
                                    SongPlayer.playSong(song.url, context, songs = spSongs)
                                }
                            }
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        GlideImage(
                            transition = CrossFade,
                            model = song.coverUri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            failure = placeholder(R.drawable.placeholder),
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(OrpheusHubRadii.CoverSmall)),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(song.title, color = primaryText, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = if (song.url.startsWith("ytmusic:")) "YT Music · ${song.singer}" else "Spotify · ${song.singer}",
                                color = secondaryText,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = com.music.spotui.ui.components.bottomBarsSpace()),
        modifier = Modifier
            .fillMaxSize()
            .background(pageBg)
    ) {
        // ── Header: big artist image with scrim + name ──
        item {
            Box(modifier = Modifier
                .fillMaxWidth()
                .height(340.dp)
            ) {
                GlideImage(
                    transition = CrossFade,
                    modifier = Modifier.fillMaxSize(),
                    model = overview.headerImage.ifBlank { overview.avatarImage },
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    loading = placeholder(R.drawable.placeholder),
                    contentDescription = "",
                )
                Box(modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.35f),
                                Color.Transparent,
                                pageBg,
                            ),
                        )
                    )
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(12.dp)
                        .wideClickable { navController.navigateUp() }
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.35f)),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.accessibility_navigate_back), tint = Color.White)
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(16.dp, 0.dp, 16.dp, 12.dp),
                ) {
                    com.music.spotui.ui.components.FitText(
                        text = displayName,
                        fontSize = 44.sp,
                        minSize = 24.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 2,
                    )
                    if (overview.verified) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(18.dp).clip(CircleShape).background(primaryAccent),
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = playIconTint, modifier = Modifier.size(13.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.verified_artist), color = primaryText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // ── Monthly listeners (compact, with tabular numerals) ──
        item {
            overview.monthlyListeners?.let {
                val activeLocale = androidx.core.os.ConfigurationCompat.getLocales(androidx.compose.ui.platform.LocalConfiguration.current)[0]
                    ?: androidx.compose.ui.text.intl.Locale.current.platformLocale
                val compact = android.icu.text.CompactDecimalFormat
                    .getInstance(activeLocale, android.icu.text.CompactDecimalFormat.CompactStyle.SHORT)
                    .format(it)
                Text(
                    text = stringResource(R.string.monthly_listeners_text, compact),
                    color = secondaryText,
                    style = OrpheusHubTypography.TabularMeta.copy(fontSize = 14.sp),
                    modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp),
                )
            }
        }

        // ── Spotify top-artist badge: STRICTLY Spotify-only (never ported onto YTM data) ──
        if (caps.canShowSpotifyTopBadge) item { ArtistTopBadge(overview.id) }

        // ── Action row: Follow / YTM status + shuffle + play ──
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp, 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    overview.popularReleases.firstOrNull()?.let { latest ->
                        GlideImage(
                            transition = CrossFade,
                            model = latest.coverUri,
                            contentDescription = latest.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 36.dp, height = 48.dp)
                                .clip(RoundedCornerShape(if (isHubMode) OrpheusHubRadii.CoverSmall else 4.dp))
                                .clickable { navController.navigate(albumRoute(latest.name, displayName, latest.spotifyId)) },
                        )
                        Spacer(Modifier.width(16.dp))
                    }
                    if (caps.canFollowSpotify) {
                        Box(modifier = Modifier.pressable(0.96f) {
                                val on = !(SongPlayer.library["spotify:artist:${overview.id}"] ?: following)
                                following = on
                                com.music.spotui.di.Haptics.toggle(on)
                                SongPlayer.setSaved("spotify:artist:${overview.id}", on)
                            }
                            .clip(RoundedCornerShape(20.dp))
                            .border(1.dp, if (isHubMode) OrpheusHubColors.Separator else Color.Gray, RoundedCornerShape(20.dp))
                            .padding(16.dp, 7.dp),
                        ) {
                            Text(
                                text = stringResource(if (SongPlayer.library["spotify:artist:${overview.id}"] ?: following) R.string.curation_button_following_state_text else R.string.curation_button_follow_state_text),
                                color = primaryText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(Modifier.width(16.dp))
                    } else if (caps.canUseYtmSubscribeStatus) {
                        val isSub = ytmSubscribed == true
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (isSub && isHubMode) OrpheusHubColors.SurfaceRaised else Color.Transparent)
                                .border(
                                    1.dp,
                                    if (isSub) primaryAccent.copy(alpha = 0.65f) else if (isHubMode) OrpheusHubColors.Separator else Color.Gray,
                                    RoundedCornerShape(20.dp),
                                )
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = if (isSub) "Подписан · YT Music" else "YT Music",
                                color = if (isSub) primaryText else secondaryText,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(Modifier.width(16.dp))
                    }
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.content_description_context_menu),
                        tint = primaryText.copy(alpha = 0.75f),
                        modifier = Modifier
                            .pressable(0.96f) { showArtistMenu = true }
                            .size(24.dp),
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_player_shuffle),
                        contentDescription = stringResource(R.string.play_mode_item_shuffle_title),
                        tint = if (isThisArtist && com.music.spotui.di.Graph.currentSongState.shuffle.value) primaryAccent else primaryText,
                        modifier = Modifier.pressable(0.96f) {
                                if (tracks.isNotEmpty()) {
                                    val songs = tracks.map { it.song }
                                    if (isYtm || songs.firstOrNull()?.url?.startsWith("ytmusic:") == true) {
                                        YtmPlayback.playYtmSongs(songs.shuffled(), 0, displayName, artistContextUri)
                                    } else {
                                        com.music.spotui.di.Graph.currentSongState.startShuffled(songs)
                                    }
                                }
                            }
                            .size(26.dp),
                    )
                    Spacer(Modifier.width(20.dp))
                    Box(modifier = Modifier.pressable(0.96f) {
                            when {
                                isThisArtist && playingNow -> SongPlayer.pause()
                                isThisArtist -> SongPlayer.play()
                                else -> playTrackAt(0)
                            }
                        }
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(primaryAccent),
                        contentAlignment = Alignment.Center,
                    ) {
                        com.music.spotui.ui.components.PlayPauseIcon(
                            playing = isThisArtist && playingNow,
                            contentDescription = if (isThisArtist && playingNow) stringResource(R.string.content_description_pause_button) else stringResource(R.string.content_description_play_button),
                            tint = playIconTint,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }

        // ── Liked songs by this artist (Spotify & YTM in Hub) ──
        if (likedByArtist.isNotEmpty()) {
            item(key = "liked-by-artist") {
                val hasYtmLiked = likedByArtist.any { it.url.startsWith("ytmusic:") }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = OrpheusHubSpacing.MinTouchTarget)
                        .clickable {
                            if (isYtm || hasYtmLiked) {
                                showYtmLikedSheet = true
                            } else {
                                navController.navigate(com.music.spotui.ui.navigation.likedByArtistRoute(overview.id, displayName))
                            }
                        }
                        .padding(16.dp, 8.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(if (isHubMode) OrpheusHubRadii.CoverSmall else 4.dp))
                            .background(
                                if (isHubMode) Brush.linearGradient(listOf(OrpheusHubColors.AiDjDoorGlow, OrpheusHubColors.Coral))
                                else Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9))),
                            ),
                    ) {
                        androidx.compose.material3.Icon(Icons.Default.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.artist_liked_songs), color = primaryText, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = androidx.compose.ui.res.pluralStringResource(R.plurals.artist_liked_songs_count, likedByArtist.size, likedByArtist.size, displayName),
                            color = secondaryText,
                            style = OrpheusHubTypography.TabularMeta.copy(fontSize = 13.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // ── HUB SECTION 1: «Новые релизы» (merged across Spotify & YTM, sorted by actual release date) ──
        if (isHubMode && hubMergedReleases.isNotEmpty()) {
            item(key = "hub-new-releases-hdr") { SectionHeader("Новые релизы", primaryText) }
            val topReleases = hubMergedReleases.take(4)
            items(topReleases, key = { it.key }) { row ->
                HubArtistReleaseRowItem(row = row) {
                    navController.navigate(
                        albumRoute(
                            row.primaryAlbum.name,
                            row.primaryAlbum.artists.ifBlank { displayName },
                            row.primaryAlbum.spotifyId,
                        ),
                    )
                }
            }
            if (hubMergedReleases.size > 4) {
                item(key = "hub-new-releases-all") {
                    ShowAllButton(isHubMode = true) {
                        navController.navigate("${Routes.ArtistReleases.route}/${android.net.Uri.encode(artistName)}?id=${android.net.Uri.encode(overview.id)}")
                    }
                }
            }
        }

        // ── Popular tracks («Популярное») ──
        if (tracks.isNotEmpty()) {
            item {
                Text(
                    text = if (isHubMode) "Популярное" else stringResource(R.string.artist_popular_tracks),
                    color = primaryText,
                    fontSize = if (isHubMode) 18.sp else 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 6.dp),
                )
            }
            val popular = tracks.take(if (showAllPopular) 10 else 5)
            val popularKeys = rowKeys("pop", popular) { it.song.spotifyTrackId.ifBlank { it.song.url.ifBlank { it.song.title } } }
            itemsIndexed(popular, key = { i, _ -> popularKeys[i] }) { index, item ->
                val isTrackYtm = isYtm || item.song.url.startsWith("ytmusic:")
                val trackSaved = if (isTrackYtm) {
                    val uri = item.song.url
                    SongPlayer.library[uri] ?: (uri in ytmSavedIds)
                } else if (item.song.spotifyTrackId.isBlank()) {
                    false
                } else {
                    SongPlayer.library["spotify:track:${item.song.spotifyTrackId}"] ?: ("spotify:track:${item.song.spotifyTrackId}" in saved)
                }
                com.music.spotui.ui.components.SwipeToQueue(item.song) {
                PopularTrackRow(
                    item = item,
                    index = index,
                    artistViewModel = artistViewModel,
                    saved = trackSaved,
                    isHubMode = isHubMode,
                    onToggleSaved = { on ->
                        if (isTrackYtm) {
                            val vid = item.song.url.removePrefix("ytmusic:track:").substringBefore('|')
                            if (vid.isNotBlank() && ytmConnected) {
                                val trackUri = "ytmusic:track:$vid"
                                SongPlayer.library[trackUri] = on
                                ytmSavedIds = if (on) ytmSavedIds + trackUri else ytmSavedIds - trackUri
                                com.music.spotui.di.Haptics.toggle(on)
                                scope.launch(Dispatchers.IO) {
                                    runCatching {
                                        if (on) YtmSessionManager.library.like(vid)
                                        else YtmSessionManager.library.removeLike(vid)
                                    }
                                }
                            }
                        } else if (item.song.spotifyTrackId.isNotBlank()) {
                            SongPlayer.setTrackSaved(item.song.spotifyTrackId, on)
                        }
                    },
                    onMore = { menuSong = item.song },
                    onPlay = { playTrackAt(index) },
                )
                }
            }
            if (tracks.size > 5) item {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(50))
                            .border(1.dp, if (isHubMode) OrpheusHubColors.Separator else AppText.copy(alpha = 0.5f), RoundedCornerShape(50))
                            .clickable { showAllPopular = !showAllPopular }
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        Text(if (showAllPopular) stringResource(R.string.profile_bio_show_less) else stringResource(R.string.audiobook_series_see_more_button), color = primaryText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // ── HUB SECTION 3: «Клипы и выступления» (official YTM clips cleanly separated) ──
        if (isHubMode && artistClips.isNotEmpty()) {
            item(key = "hub-clips-hdr") { SectionHeader("Клипы и выступления", primaryText) }
            items(artistClips, key = { "clip-${it.clip.videoId}" }) { clipRow ->
                HubArtistClipRowItem(row = clipRow) {
                    YtmPlayback.playVideo(clipRow.clip)
                }
            }
        }

        // ── SPOTIFY-MODE Popular releases (preserved in native Spotify mode) ──
        if (!isHubMode && overview.popularReleases.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.popular_releases_section_title), primaryText) }
            val popularReleases = overview.popularReleases.take(4)
            val popularReleaseKeys = rowKeys("release", popularReleases) { it.spotifyId.ifBlank { it.name } }
            itemsIndexed(popularReleases, key = { i, _ -> popularReleaseKeys[i] }) { _, album ->
                ReleaseRow(album) {
                    navController.navigate(albumRoute(album.name, album.artists.ifBlank { displayName }, album.spotifyId))
                }
            }
            if (overview.popularReleases.size > 4) {
                item {
                    ShowAllButton(isHubMode = false) {
                        navController.navigate("${Routes.ArtistReleases.route}/${android.net.Uri.encode(artistName)}?id=${android.net.Uri.encode(overview.id)}")
                    }
                }
            }
        }

        // ── About ──
        if (!overview.biography.isNullOrBlank()) {
            item { SectionHeader(stringResource(R.string.creator_biography_section_title), primaryText) }
            item {
                Box(modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp, 4.dp)
                    .clip(RoundedCornerShape(if (isHubMode) OrpheusHubRadii.Action else 10.dp))
                    .background(surfaceBg)
                ) {
                    Column {
                        if (overview.avatarImage.isNotBlank()) {
                            GlideImage(
                                transition = CrossFade,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(200.dp),
                                model = overview.avatarImage,
                                contentScale = ContentScale.Crop,
                                failure = placeholder(R.drawable.placeholder),
                                contentDescription = "",
                            )
                        }
                        overview.monthlyListeners?.let {
                            Text(
                                text = stringResource(R.string.monthly_listeners_text, grouped(it)),
                                color = primaryText,
                                style = OrpheusHubTypography.TabularStat.copy(fontSize = 15.sp),
                                modifier = Modifier.padding(14.dp, 12.dp, 14.dp, 4.dp),
                            )
                        }
                        Text(
                            text = com.music.spotui.ui.components.rememberLinkedText(overview.biography.orEmpty(), primaryAccent),
                            color = secondaryText,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(14.dp, 4.dp, 14.dp, 16.dp),
                        )
                    }
                }
            }
        }

        // ── Fans also like ──
        if (overview.relatedArtists.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.fans_also_like_section_title), primaryText) }
            item {
                LazyRow(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 0.dp),
                ) {
                    val relatedKeys = rowKeys("related", overview.relatedArtists) { it.id.ifBlank { it.name } }
                    items(overview.relatedArtists.size, key = { relatedKeys[it] }) { i ->
                        RelatedArtistCard(overview.relatedArtists[i]) {
                            navController.navigate(artistRoute(overview.relatedArtists[i].name, overview.relatedArtists[i].id))
                        }
                    }
                }
            }
        }

        // ── Appears on ──
        if (overview.appearsOn.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.appears_on_section_title), primaryText) }
            item {
                LazyRow(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 0.dp),
                ) {
                    val appearsOnKeys = rowKeys("appears", overview.appearsOn) { it.spotifyId.ifBlank { it.name } }
                    items(overview.appearsOn.size, key = { appearsOnKeys[it] }) { i ->
                        ReleaseCard(overview.appearsOn[i]) {
                            navController.navigate(albumRoute(overview.appearsOn[i].name, overview.appearsOn[i].artists, overview.appearsOn[i].spotifyId))
                        }
                    }
                }
            }
        }
    }
    // Title bar that fades in once the header has scrolled away.
    val collapsed by remember { androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    androidx.compose.animation.AnimatedVisibility(
        visible = collapsed,
        enter = androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.fadeOut(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(collapsedBarBg)
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 12.dp),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.accessibility_navigate_back), tint = primaryText,
                modifier = Modifier.wideClickable(horizontal = 12.dp, vertical = 15.dp) { navController.navigateUp() }.size(26.dp),
            )
            Text(
                displayName, color = primaryText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.weight(1f).padding(end = 26.dp).titleMarquee(iterations = 3),
            )
        }
    }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HubArtistReleaseRowItem(
    row: HubArtistReleaseRow,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .pressable(0.97f, onClick = onClick)
            .padding(horizontal = OrpheusHubSpacing.CompactHorizontalPadding, vertical = 7.dp),
    ) {
        GlideImage(
            transition = CrossFade,
            model = row.coverUri,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(OrpheusHubRadii.Cover)),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.title,
                color = OrpheusHubColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = row.subtitle,
                color = OrpheusHubColors.TextSecondary,
                style = OrpheusHubTypography.TabularMeta,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HubArtistClipRowItem(
    row: HubArtistClipRow,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .pressable(0.97f, onClick = onClick)
            .padding(horizontal = OrpheusHubSpacing.CompactHorizontalPadding, vertical = 7.dp),
    ) {
        GlideImage(
            transition = CrossFade,
            model = row.clip.thumbnailUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            modifier = Modifier
                .size(width = 72.dp, height = 46.dp)
                .clip(RoundedCornerShape(OrpheusHubRadii.CoverSmall)),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.clip.title,
                color = OrpheusHubColors.TextPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = row.badgeSubtitle,
                color = OrpheusHubColors.TextSecondary,
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (row.clip.durationText.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = row.clip.durationText,
                color = OrpheusHubColors.TextMuted,
                style = OrpheusHubTypography.TabularMeta,
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
private fun PopularTrackRow(
    item: ArtistTrackUi,
    index: Int,
    artistViewModel: ArtistViewModel,
    saved: Boolean,
    isHubMode: Boolean = false,
    onToggleSaved: (Boolean) -> Unit,
    onMore: () -> Unit,
    onPlay: () -> Unit,
) {
    val song = item.song
    val accent = if (isHubMode) OrpheusHubColors.Coral else SpotifyGreen
    val primaryText = if (isHubMode) OrpheusHubColors.TextPrimary else AppText
    val secondaryText = if (isHubMode) OrpheusHubColors.TextSecondary else AppText.copy(alpha = 0.7f)
    val titleColor =
        if (song.id == artistViewModel.currentSongId.value) accent else primaryText

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            // A mouse's right click opens the same menu as the long press (DeX, tablets).
            .secondaryClick(onMore)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onLongClick = onMore,
                onClick = onPlay,
            )
            .padding(16.dp, 6.dp),
    ) {
        Text(
            text = "${index + 1}",
            color = secondaryText,
            style = OrpheusHubTypography.TabularMeta.copy(fontSize = 14.5.sp),
            modifier = Modifier.width(24.dp),
        )
        GlideImage(
            transition = CrossFade,
            modifier = Modifier
                .padding(8.dp, 0.dp, 12.dp, 0.dp)
                .size(48.dp)
                .clip(RoundedCornerShape(if (isHubMode) OrpheusHubRadii.CoverSmall else 4.dp)),
            model = song.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = song.title, color = titleColor, fontSize = 15.5.sp, fontWeight = if (isHubMode) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (song.explicit) { ExplicitBadge(); Spacer(Modifier.width(6.dp)) }
                Text(
                    text = item.playcount?.let { grouped(it) } ?: song.singer,
                    color = secondaryText,
                    style = OrpheusHubTypography.TabularMeta.copy(fontSize = 13.sp),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        if (saved) {
            LikeButton(liked = true, size = 22.dp) { onToggleSaved(false) }
            Spacer(Modifier.width(16.dp))
        }
        Icon(
            Icons.Default.MoreVert,
            contentDescription = stringResource(R.string.content_description_context_menu),
            tint = secondaryText,
            modifier = Modifier.pressable(0.96f) { onMore() }
                .size(24.dp),
        )
    }
}

/**
 * A key per row of a lazy list, so a row keeps its place (and its state) when the list around it
 * changes: [prefix] and the entry's [id], with a counter on repeats. The prefix keeps the lists
 * of one page apart.
 */
private fun <T> rowKeys(prefix: String, list: List<T>, id: (T) -> String): List<String> {
    val seen = HashMap<String, Int>()
    return list.map { e ->
        val k = "$prefix:${id(e)}"
        val n = (seen[k] ?: 0) + 1
        seen[k] = n
        if (n == 1) k else "$k#$n"
    }
}

@Composable
private fun SectionHeader(title: String, color: Color = AppText) {
    Text(
        text = title,
        color = color,
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 8.dp),
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ReleaseCard(album: AlbumsModel, onClick: () -> Unit) {
    Column(
        modifier = Modifier.pressable(0.96f) { onClick() }
            .width(140.dp)
            .padding(4.dp)
            ,
    ) {
        GlideImage(
            transition = CrossFade,
            modifier = Modifier
                .size(132.dp)
                .clip(RoundedCornerShape(6.dp)),
            model = album.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Spacer(Modifier.height(6.dp))
        Text(text = album.name, color = AppText, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Text(
            text = album.year.ifBlank { album.artists }.let { if (album.year.isNotBlank()) "${album.year} • Album" else it },
            color = AppMuted,
            fontSize = 11.sp,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ReleaseRow(album: AlbumsModel, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.pressable(0.96f) { onClick() }
            .fillMaxWidth()
            .padding(16.dp, 6.dp)
            ,
    ) {
        GlideImage(
            transition = CrossFade,
            modifier = Modifier
                .size(88.dp)
                .clip(RoundedCornerShape(4.dp)),
            model = album.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = album.name, color = AppText, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            val kind = when (album.type.uppercase()) {
                "SINGLE" -> stringResource(R.string.album_type_single); "EP" -> stringResource(R.string.album_type_ep)
                "COMPILATION" -> stringResource(R.string.album_type_compilation); "" -> ""
                else -> stringResource(R.string.album_type_album)
            }
            val year = releaseYear(album)
            Text(
                text = listOf(year, kind).filter { it.isNotBlank() }.joinToString(" • "),
                color = AppMuted,
                fontSize = 13.sp,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun ShowAllButton(isHubMode: Boolean = false, onClick: () -> Unit) {
    Box(modifier = Modifier.pressable(0.96f) { onClick() }
        .padding(16.dp, 10.dp, 16.dp, 4.dp)
        .heightIn(min = 40.dp)
        .clip(RoundedCornerShape(20.dp))
        .border(1.dp, if (isHubMode) OrpheusHubColors.Separator else Color.Gray, RoundedCornerShape(20.dp))
        .padding(20.dp, 8.dp),
    ) {
        Text(
            text = stringResource(R.string.composer_section_button_show_all),
            color = if (isHubMode) OrpheusHubColors.TextPrimary else AppText,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Release-year helper: Spotify release dates come as "2024" or "2024-05-17". */
private fun releaseYear(album: AlbumsModel): String = album.year

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ArtistReleasesScreen(navController: NavController, artistName: String, artistId: String = "") {
    val artistViewModel: ArtistViewModel = viewModel()
    val overview by artistViewModel.overview.collectAsState()

    LaunchedEffect(artistName, artistId) { artistViewModel.loadArtistOverview(artistName, artistId) }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(AppBackground.toArgb()))
    ) {
        val data = (overview as? Response.Success)?.data
        val releases = data?.popularReleases ?: emptyList()
        val featuredOn = data?.appearsOn ?: emptyList()
        // Spotify's Releases view: filter chips + a "Latest release" spotlight,
        // then releases grouped by kind, newest first.
        // Spotify names the kinds in capitals ("ALBUM", "SINGLE"…): compared without case.
        val albums = releases.filter { it.type.lowercase() == "album" || it.type.lowercase() == "compilation" }
        val singles = releases.filter { it.type.lowercase() == "single" || it.type.lowercase() == "ep" }
        val untyped = releases.filter { it.type.lowercase() !in setOf("album", "compilation", "single", "ep") }
        val latest = releases.maxByOrNull { it.time }
        var filter by remember { mutableStateOf("") } // "" | "albums" | "singles" | "featured"

        fun openAlbum(album: AlbumsModel) {
            navController.navigate(albumRoute(album.name, album.artists.ifBlank { artistName }, album.spotifyId))
        }

        LazyColumn(
            contentPadding = PaddingValues(bottom = com.music.spotui.ui.components.bottomBarsSpace()),
            modifier = Modifier
                .fillMaxSize()
                .background(Color(AppBackground.toArgb()))
        ) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(16.dp, 12.dp, 16.dp, 12.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "",
                        tint = AppText,
                        modifier = Modifier.widePressable(horizontal = 16.dp, vertical = 12.dp, pressedScale = 0.96f) { navController.navigateUp() }
                            .size(26.dp),
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = stringResource(R.string.releases_title),
                        color = AppText,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            item {
                Row(modifier = Modifier.padding(12.dp, 0.dp, 12.dp, 8.dp)) {
                    ReleaseFilterChip(stringResource(R.string.artist_releases_albums), filter == "albums") {
                        filter = if (filter == "albums") "" else "albums"
                    }
                    Spacer(Modifier.width(8.dp))
                    ReleaseFilterChip(stringResource(R.string.artist_releases_singles), filter == "singles") {
                        filter = if (filter == "singles") "" else "singles"
                    }
                    if (featuredOn.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        ReleaseFilterChip("Featured on", filter == "featured") {
                            filter = if (filter == "featured") "" else "featured"
                        }
                    }
                }
            }
            if (overview is Response.Loading) {
                item { Loader() }
            }
            // One key per row across the whole list (the latest release is also among the albums).
            val albumKeys = rowKeys("album", albums) { it.spotifyId.ifBlank { it.name } }
            val singleKeys = rowKeys("single", singles) { it.spotifyId.ifBlank { it.name } }
            val featuredKeys = rowKeys("featured", featuredOn) { it.spotifyId.ifBlank { it.name } }
            val untypedKeys = rowKeys("untyped", untyped) { it.spotifyId.ifBlank { it.name } }
            when (filter) {
                "albums" -> items(albums.size, key = { albumKeys[it] }) { i -> ReleaseRow(albums[i]) { openAlbum(albums[i]) } }
                "singles" -> items(singles.size, key = { singleKeys[it] }) { i -> ReleaseRow(singles[i]) { openAlbum(singles[i]) } }
                "featured" -> items(featuredOn.size, key = { featuredKeys[it] }) { i -> ReleaseRow(featuredOn[i]) { openAlbum(featuredOn[i]) } }
                else -> {
                    latest?.let {
                        item { ReleaseSectionHeader(stringResource(R.string.latest_release_title)) }
                        item(key = "latest") { ReleaseRow(it) { openAlbum(it) } }
                    }
                    if (albums.isNotEmpty()) {
                        item { ReleaseSectionHeader(stringResource(R.string.artist_releases_albums)) }
                        items(albums.size, key = { albumKeys[it] }) { i -> ReleaseRow(albums[i]) { openAlbum(albums[i]) } }
                    }
                    if (singles.isNotEmpty()) {
                        item { ReleaseSectionHeader(stringResource(R.string.artist_releases_singles)) }
                        items(singles.size, key = { singleKeys[it] }) { i -> ReleaseRow(singles[i]) { openAlbum(singles[i]) } }
                    }
                    if (untyped.isNotEmpty()) {
                        if (albums.isEmpty() && singles.isEmpty()) {
                            item { ReleaseSectionHeader(stringResource(R.string.popular_releases_section_title)) }
                        }
                        items(untyped.size, key = { untypedKeys[it] }) { i -> ReleaseRow(untyped[i]) { openAlbum(untyped[i]) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseSectionHeader(title: String) {
    Text(
        text = title,
        color = AppText,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = Modifier.padding(16.dp, 18.dp, 16.dp, 8.dp),
    )
}

@Composable
private fun ReleaseFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val isHubMode = AppModePref.mode == AppMode.HUB
    val bg = when {
        isHubMode && selected -> OrpheusHubColors.FilterChipActiveBg
        isHubMode -> OrpheusHubColors.FilterChipInactiveBg
        selected -> com.music.spotui.ui.theme.AppAccent
        else -> tone(0xFF2A2A2A)
    }
    val fg = when {
        isHubMode && selected -> OrpheusHubColors.FilterChipActiveFg
        isHubMode -> OrpheusHubColors.TextPrimary
        selected -> Color.Black
        else -> AppText
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.pressable(0.96f) { onClick() }
            .heightIn(min = if (isHubMode) OrpheusHubSpacing.MinTouchTarget else 36.dp)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun RelatedArtistCard(artist: ArtistsModel, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.pressable(0.96f) { onClick() }
            .width(130.dp)
            .padding(4.dp)
            ,
    ) {
        GlideImage(
            transition = CrossFade,
            modifier = Modifier
                .size(122.dp)
                .clip(CircleShape),
            model = artist.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Spacer(Modifier.height(6.dp))
        Text(text = artist.name, color = AppText, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Text(text = stringResource(R.string.artist_subtitle), color = AppMuted, fontSize = 11.sp)
    }
}
