package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.Playlist
import app.myspoti.api.best
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.isYtmKey
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.YtmPlayback
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.components.AiDjLaunchHost
import com.music.spotui.ui.components.DualCoverBox
import com.music.spotui.ui.components.OrpheusHeader
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.YouTubeMusicBadge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class YtmMoodChipUi(val label: String, val params: String? = null)

private val DefaultYtmMoodChips = listOf(
    YtmMoodChipUi("Энергия"),
    YtmMoodChipUi("Релакс"),
    YtmMoodChipUi("Тренировка"),
    YtmMoodChipUi("В дорогу"),
    YtmMoodChipUi("Фокус"),
)

/**
 * Native YouTube Music Home screen (`#030303` dark surface, mood chips, Quick Picks,
 * Supermix / Mixes for you, and 16:9 clips & performances).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun YtmHomeScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by DualHomeRepository.homeState.collectAsState()
    val account by AccountRepository.status.collectAsState()
    var selectedChip by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var showAiSheet by remember { mutableStateOf(false) }
    var showYtmLogin by remember { mutableStateOf(false) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }

    LaunchedEffect(account.ytmConnected) {
        if (account.ytmConnected) DualHomeRepository.loadHome()
    }

    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }
    AiDjLaunchHost(
        open = showAiSheet,
        navController = navController,
        onDismiss = { showAiSheet = false },
    )
    if (showYtmLogin) {
        YtmSignInDialog(onDismiss = { showYtmLogin = false })
    }

    val chips = remember(state.ytmChips) {
        if (state.ytmChips.isNotEmpty()) state.ytmChips.map { YtmMoodChipUi(it.title, it.params) }
        else DefaultYtmMoodChips
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            scope.launch {
                refreshing = true
                DualHomeRepository.loadHome(force = true)
                refreshing = false
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.YtmBackground),
    ) {
        LazyColumn(
            contentPadding = PaddingValues(bottom = bottomBarsSpace() + 16.dp),
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusColors.YtmBackground),
        ) {
            item(key = "header") {
                OrpheusHeader(
                    title = "Music",
                    showYtmLogo = true,
                    avatarBg = OrpheusColors.YtmSurfaceRaised,
                    textColor = Color.White,
                    initial = account.ytmUser?.trim()?.firstOrNull()?.uppercase() ?: "M",
                    onSearchClick = { navController.navigate(Routes.Search.route) },
                    onAvatarClick = { navController.navigate(Routes.Settings.route) },
                )
            }

            item(key = "chips") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(bottom = 18.dp),
                ) {
                    items(chips, key = { it.label }) { chip ->
                        val active = (selectedChip ?: chips.firstOrNull()?.label) == chip.label
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) Color.White else Color(0xFF1D1D1D))
                                .border(
                                    width = 1.dp,
                                    color = if (active) Color.White else Color(0xFF2C2C2C),
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    val nextLabel = if (selectedChip == chip.label) null else chip.label
                                    selectedChip = nextLabel
                                    scope.launch {
                                        DualHomeRepository.loadHome(
                                            force = true,
                                            ytmChipParams = if (nextLabel != null) chip.params else null,
                                        )
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = chip.label,
                                color = if (active) Color(0xFF030303) else Color(0xFFF2F2F2),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            if (!account.ytmConnected) {
                item(key = "ytm-login-prompt") {
                    YtmNativeConnectCard { showYtmLogin = true }
                }
                return@LazyColumn
            }

            item(key = "quick-picks-hdr") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "Быстрый выбор",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.dp, Color(0xFF333333), RoundedCornerShape(14.dp))
                            .clickable { showAiSheet = true }
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = "ИИ DJ",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            val quickPicks = state.ytmQuickPicks.take(4)
            if (quickPicks.isNotEmpty()) {
                items(quickPicks, key = { "qp:${it.uri}" }) { track ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                YtmPlayback.playDualTrack(track, quickPicks, contextName = "Быстрый выбор")
                            }
                            .padding(horizontal = 20.dp, vertical = 7.dp),
                    ) {
                        DualCoverBox(
                            coverUri = track.coverUri,
                            fallbackColorArgb = 0xFF20222EL,
                            cornerRadius = 4.dp,
                            modifier = Modifier.size(48.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = track.artist,
                                color = Color(0xFFAAAAAA),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = null,
                            tint = Color(0xFF888888),
                            modifier = Modifier
                                .size(28.dp)
                                .clickable { menuSong = DualCatalogService.toSongsModel(track) }
                                .padding(4.dp),
                        )
                    }
                }
            }

            val ytmMixes = (state.mainRecommendations.filter { it.service == ServiceSource.YTM } + state.ytmShelf)
                .distinctBy { it.uri.ifBlank { it.id } }
            if (ytmMixes.isNotEmpty()) {
                item(key = "mixes-hdr") {
                    Text(
                        text = "Супермикс и подборки",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                    )
                }
                item(key = "mixes-row") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(ytmMixes, key = { it.uri.ifBlank { it.id } }) { card ->
                            YtmNativeSquareCard(card = card) {
                                YtmPlayback.openRecCard(navController, card)
                            }
                        }
                    }
                }
            }

            if (state.ytmVideos.isNotEmpty()) {
                item(key = "clips-hdr") {
                    Text(
                        text = "Клипы и выступления",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                    )
                }
                item(key = "clips-row") {
                    VideosShelf16x9(
                        videos = state.ytmVideos.take(10),
                        showCornerBadge = false,
                        cornerRadius = 8.dp,
                        onClick = { YtmPlayback.playVideo(it) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YtmExploreScreen(navController: NavController) {
    val state by DualHomeRepository.exploreState.collectAsState()
    val account by AccountRepository.status.collectAsState()
    var showYtmLogin by remember { mutableStateOf(false) }

    LaunchedEffect(account.ytmConnected) {
        if (account.ytmConnected) DualHomeRepository.loadExplore()
    }
    if (showYtmLogin) {
        YtmSignInDialog(onDismiss = { showYtmLogin = false })
    }

    LazyColumn(
        contentPadding = PaddingValues(bottom = bottomBarsSpace() + 16.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.YtmBackground),
    ) {
        item(key = "header") {
            OrpheusHeader(
                title = "Навигатор",
                showYtmLogo = true,
                avatarBg = OrpheusColors.YtmSurfaceRaised,
                textColor = Color.White,
                initial = account.ytmUser?.trim()?.firstOrNull()?.uppercase() ?: "M",
                onSearchClick = { navController.navigate(Routes.Search.route) },
                onAvatarClick = { navController.navigate(Routes.Settings.route) },
            )
        }
        if (!account.ytmConnected) {
            item { YtmNativeConnectCard { showYtmLogin = true } }
            return@LazyColumn
        }
        val ytReleases = state.newReleases.filter { it.service == ServiceSource.YTM }
        if (ytReleases.isNotEmpty()) {
            item {
                Text(
                    text = "Новые альбомы и синглы",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 12.dp),
                )
            }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(ytReleases, key = { it.uri }) { card ->
                        YtmNativeSquareCard(card = card) { YtmPlayback.openRecCard(navController, card) }
                    }
                }
            }
        }
        if (state.ytmCharts.isNotEmpty()) {
            item {
                Text(
                    text = "Чарты YouTube Music",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                )
            }
            items(state.ytmCharts.take(8), key = { it.track.uri }) { row ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { YtmPlayback.playDualTrack(row.track, state.ytmCharts.map { it.track }, "Чарты YT Music") }
                        .padding(horizontal = 20.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = row.rank.toString(),
                        color = if (row.rank == 1) OrpheusColors.YtmAccent else Color(0xFFAAAAAA),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(20.dp),
                    )
                    DualCoverBox(
                        coverUri = row.track.coverUri,
                        fallbackColorArgb = 0xFF212121L,
                        cornerRadius = 4.dp,
                        modifier = Modifier.size(44.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(row.track.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(row.track.artist, color = Color(0xFFAAAAAA), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (state.videosAndLives.isNotEmpty()) {
            item {
                Text(
                    text = "Клипы и лайвы",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                )
            }
            item {
                VideosShelf16x9(
                    videos = state.videosAndLives.take(10),
                    showCornerBadge = false,
                    cornerRadius = 8.dp,
                    onClick = { YtmPlayback.playVideo(it) },
                )
            }
        }
        item {
            Text(
                text = "Настроения и жанры",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
            )
        }
        item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            ) {
                state.moods.forEach { mood ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1D1D1D))
                            .border(1.dp, Color(0xFF2C2C2C), RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(mood.title, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

private enum class YtmLibraryFilter(val label: String) {
    PLAYLISTS("Плейлисты"),
    SONGS("Песни"),
    ALBUMS("Альбомы"),
    ARTISTS("Исполнители"),
    DOWNLOADED("Скачанные"),
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun YtmLibraryScreen(navController: NavController) {
    val context = LocalContext.current
    val account by AccountRepository.status.collectAsState()
    var filter by remember { mutableStateOf(YtmLibraryFilter.PLAYLISTS) }
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var likedTracks by remember { mutableStateOf<List<app.myspoti.api.Track>>(emptyList()) }
    var showYtmLogin by remember { mutableStateOf(false) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }

    LaunchedEffect(account.ytmConnected) {
        if (account.ytmConnected) {
            withContext(Dispatchers.IO) {
                playlists = runCatching { YtmSessionManager.library.playlists() }.getOrDefault(emptyList())
                likedTracks = runCatching { YtmSessionManager.library.likedTracks(0, 60).items }.getOrDefault(emptyList())
            }
        }
    }
    if (showYtmLogin) {
        YtmSignInDialog(onDismiss = { showYtmLogin = false })
    }
    menuSong?.let { sel ->
        SongOptionsSheet(song = sel, navController = navController, context = context, onDismiss = { menuSong = null })
    }

    val downloadedYtmTracks = remember(OfflineStore.tracks.size) {
        OfflineStore.tracks.values.filter { isYtmKey(it.trackId) }.sortedByDescending { it.addedAt }
    }
    val likedSongsModels = remember(likedTracks) {
        likedTracks.map { t ->
            val vid = t.uri.substringAfterLast(':')
            SongsModel(
                id = "ytm:$vid".hashCode() and 0x7fffffff,
                title = t.name,
                album = t.album?.name.orEmpty(),
                singer = t.artists.joinToString(", ") { it.name },
                coverUri = t.album?.images?.best(200)?.url.orEmpty(),
                url = "ytmusic:track:$vid",
                spotifyTrackId = "",
                explicit = t.explicit,
                durationMs = t.durationMs.toInt(),
            )
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(bottom = bottomBarsSpace() + 16.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.YtmBackground),
    ) {
        item(key = "header") {
            OrpheusHeader(
                title = "Библиотека",
                showYtmLogo = true,
                avatarBg = OrpheusColors.YtmSurfaceRaised,
                textColor = Color.White,
                initial = account.ytmUser?.trim()?.firstOrNull()?.uppercase() ?: "M",
                onSearchClick = { navController.navigate(Routes.Search.route) },
                onAvatarClick = { navController.navigate(Routes.Settings.route) },
            )
        }
        item(key = "ytm-lib-chips") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 14.dp),
            ) {
                items(YtmLibraryFilter.entries, key = { it.name }) { chip ->
                    val active = filter == chip
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) Color.White else Color(0xFF1D1D1D))
                            .border(
                                width = 1.dp,
                                color = if (active) Color.White else Color(0xFF2C2C2C),
                                shape = RoundedCornerShape(8.dp),
                            )
                            .clickable { filter = chip }
                            .padding(horizontal = 13.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = chip.label,
                            color = if (active) Color(0xFF030303) else Color(0xFFF2F2F2),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
        if (!account.ytmConnected && filter != YtmLibraryFilter.DOWNLOADED) {
            item { YtmNativeConnectCard { showYtmLogin = true } }
            return@LazyColumn
        }

        when (filter) {
            YtmLibraryFilter.PLAYLISTS -> {
                item(key = "ytm-liked-row") {
                    val likedDownloaded = OfflineCollections.isDownloaded("ytmusic:collection:liked")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { navController.navigate(Routes.LikedYtm.route) }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF281219)),
                        ) {
                            Icon(Icons.Default.Favorite, null, tint = OrpheusColors.YouTubeMusicBrand, modifier = Modifier.size(24.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Понравившиеся", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text("YouTube Music · Автоплейлист", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                        }
                        if (likedDownloaded) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(16.dp))
                        }
                    }
                }
                items(playlists.filterNot { it.uri.endsWith(":LM") }, key = { it.uri }) { pl ->
                    val id = pl.uri.substringAfterLast(':').removePrefix("VL")
                    val itemUri = "ytmusic:playlist:$id"
                    val isDl = OfflineCollections.isDownloaded(itemUri)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { navController.navigate(playlistRoute(itemUri, pl.name)) }
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        val cover = pl.images.best(200)?.url.orEmpty()
                        DualCoverBox(
                            coverUri = cover,
                            fallbackColorArgb = 0xFF1E1E1EL,
                            cornerRadius = 6.dp,
                            modifier = Modifier.size(54.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(pl.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(pl.owner, pl.trackCount.takeIf { it > 0 }?.let { "$it треков" }).joinToString(" · ").ifBlank { "Плейлист" },
                                color = Color(0xFFAAAAAA),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (isDl) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
            YtmLibraryFilter.SONGS -> {
                if (likedSongsModels.isEmpty()) {
                    item {
                        Text(
                            text = "Нет понравившихся песен",
                            color = Color(0xFF888888),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        )
                    }
                } else {
                    items(likedSongsModels.size, key = { "song:${likedSongsModels[it].url}" }) { idx ->
                        val s = likedSongsModels[idx]
                        val isDl = OfflineStore.isDownloaded("ytm:${s.url.removePrefix("ytmusic:track:")}")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { YtmPlayback.playYtmSongs(likedSongsModels, idx, "Песни YT Music", "ytmusic:collection:liked") }
                                .padding(horizontal = 20.dp, vertical = 7.dp),
                        ) {
                            DualCoverBox(coverUri = s.coverUri, fallbackColorArgb = 0xFF1E1E1EL, cornerRadius = 4.dp, modifier = Modifier.size(48.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(s.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(s.singer, color = Color(0xFFAAAAAA), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (isDl) {
                                Icon(Icons.Default.ArrowDownward, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(15.dp))
                            }
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = null,
                                tint = Color(0xFF888888),
                                modifier = Modifier.size(28.dp).clickable { menuSong = s }.padding(4.dp),
                            )
                        }
                    }
                }
            }
            YtmLibraryFilter.ALBUMS -> {
                val albums = likedTracks.mapNotNull { it.album }.distinctBy { it.uri }
                if (albums.isEmpty()) {
                    item {
                        Text(
                            text = "Альбомы из ваших треков появятся здесь",
                            color = Color(0xFF888888),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        )
                    }
                } else {
                    items(albums, key = { it.uri }) { al ->
                        val albumId = al.uri.substringAfterLast(':')
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { navController.navigate(albumRoute(al.name, "YouTube Music", "ytmusic:album:$albumId")) }
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                        ) {
                            DualCoverBox(coverUri = al.images.best(200)?.url.orEmpty(), fallbackColorArgb = 0xFF1E1E1EL, cornerRadius = 6.dp, modifier = Modifier.size(52.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(al.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("YouTube Music · Альбом", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            YtmLibraryFilter.ARTISTS -> {
                val artists = likedTracks.flatMap { it.artists }.filter { it.uri.isNotBlank() }.distinctBy { it.uri }
                if (artists.isEmpty()) {
                    item {
                        Text(
                            text = "Исполнители из ваших треков появятся здесь",
                            color = Color(0xFF888888),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        )
                    }
                } else {
                    items(artists, key = { it.uri }) { ar ->
                        val artistId = if (ar.uri.startsWith("ytmusic:artist:")) ar.uri else "ytmusic:artist:${ar.uri.substringAfterLast(':')}"
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { navController.navigate(artistRoute(ar.name, artistId)) }
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                        ) {
                            DualCoverBox(coverUri = "", fallbackColorArgb = 0xFF232323L, fallbackTitle = ar.name, cornerRadius = 26.dp, modifier = Modifier.size(52.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ar.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("YouTube Music · Исполнитель", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            YtmLibraryFilter.DOWNLOADED -> {
                val dlCollections = OfflineCollections.collections.values.filter { it.uri.startsWith("ytmusic:") }
                items(dlCollections.size, key = { "dl-col:${dlCollections.elementAt(it).uri}" }) { idx ->
                    val col = dlCollections.elementAt(idx)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (col.uri == "ytmusic:collection:liked") navController.navigate(Routes.LikedYtm.route)
                                else if (col.uri.startsWith("ytmusic:album:")) navController.navigate(albumRoute(col.name, "YouTube Music", col.uri))
                                else navController.navigate(playlistRoute(col.uri, col.name))
                            }
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        DualCoverBox(coverUri = "", fallbackColorArgb = 0xFF1F2421L, fallbackTitle = col.name, cornerRadius = 6.dp, modifier = Modifier.size(52.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(col.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${col.trackIds.size} треков · Офлайн", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                        }
                        Icon(Icons.Default.ArrowDownward, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(16.dp))
                    }
                }
                if (downloadedYtmTracks.isEmpty() && dlCollections.isEmpty()) {
                    item {
                        Text(
                            text = "Нет скачанных треков YouTube Music",
                            color = Color(0xFF888888),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        )
                    }
                } else {
                    items(downloadedYtmTracks.size, key = { "dl:${downloadedYtmTracks[it].trackId}" }) { idx ->
                        val t = downloadedYtmTracks[idx]
                        val s = OfflineStore.toSong(t)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    LocalPlayer.play(downloadedYtmTracks.map(OfflineStore::toLocalTrack), idx, context = "Скачанные YT Music")
                                }
                                .padding(horizontal = 20.dp, vertical = 7.dp),
                        ) {
                            DualCoverBox(coverUri = s.coverUri, fallbackColorArgb = 0xFF1E1E1EL, cornerRadius = 4.dp, modifier = Modifier.size(48.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(t.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${t.artist} · офлайн", color = Color(0xFFAAAAAA), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(Icons.Default.ArrowDownward, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(15.dp))
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = null,
                                tint = Color(0xFF888888),
                                modifier = Modifier.size(28.dp).clickable { menuSong = s }.padding(4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Placeholder route for YouTube Music `Samples` tab until full vertical video player integration in Ticket 05.
 */
@Composable
fun YtmSamplesScreen(navController: NavController) {
    val account by AccountRepository.status.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.YtmBackground)
            .padding(bottom = bottomBarsSpace()),
    ) {
        OrpheusHeader(
            title = stringResource(app.myspoti.engine.R.string.nav_samples),
            showYtmLogo = true,
            avatarBg = OrpheusColors.YtmSurfaceRaised,
            textColor = Color.White,
            initial = account.ytmUser?.trim()?.firstOrNull()?.uppercase() ?: "M",
            onSearchClick = { navController.navigate(Routes.Search.route) },
            onAvatarClick = { navController.navigate(Routes.Settings.route) },
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(OrpheusColors.YtmSurface)
                        .border(1.dp, Color(0xFF2C2C2C), CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = OrpheusColors.YtmAccent,
                        modifier = Modifier.size(32.dp),
                    )
                }
                Text(
                    text = stringResource(app.myspoti.engine.R.string.nav_samples),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(app.myspoti.engine.R.string.ytm_samples_placeholder_subtitle),
                    color = Color(0xFFAAAAAA),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun YtmNativeSquareCard(card: DualRecCard, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(132.dp)
            .pressable(0.97f, onClick = onClick),
    ) {
        DualCoverBox(
            coverUri = card.coverUri,
            fallbackColorArgb = card.fallbackColorArgb,
            fallbackTitle = card.title,
            cornerRadius = 8.dp,
            modifier = Modifier.size(132.dp),
        )
        Spacer(Modifier.height(7.dp))
        Text(card.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (card.subtitle.isNotBlank()) {
            Text(card.subtitle, color = Color(0xFFAAAAAA), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun YtmNativeConnectCard(onSignIn: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(OrpheusColors.YtmSurface)
            .border(1.dp, Color(0xFF2A2A2A), RoundedCornerShape(14.dp))
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            YouTubeMusicBadge(modifier = Modifier.size(22.dp))
            Text("YouTube Music", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = "Войдите в аккаунт YouTube Music, чтобы видеть «Быстрый выбор», «Супермикс», историю и клипы.",
            color = Color(0xFFAAAAAA),
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        Button(
            onClick = onSignIn,
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF030303)),
            shape = RoundedCornerShape(20.dp),
        ) {
            Text("Войти в YouTube Music", fontWeight = FontWeight.Bold)
        }
    }
}
