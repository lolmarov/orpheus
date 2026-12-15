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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.Category
import app.myspoti.api.best
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.ChartTrack
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.MoodItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.AiDjLaunchHost
import com.music.spotui.ui.components.AiWaveformGlyph
import com.music.spotui.ui.components.DualCoverBox
import com.music.spotui.ui.components.SwipeToQueue
import com.music.spotui.ui.components.OrpheusHeader
import com.music.spotui.ui.components.ServiceCornerBadge
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.ShelfSection
import com.music.spotui.ui.components.ShelfStyle
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.VideosShelf16x9
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.hasMixedServices
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.allRecsRoute
import com.music.spotui.ui.navigation.categoryRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.OrpheusColors
import kotlinx.coroutines.launch

/**
 * Mode-aware Explore tab ("Обзор"):
 * - HUB -> Screen 05 (New releases, Moods, Current Charts Spotify | YT Music, Videos & Lives 16:9)
 * - YTM -> Native #030303 YouTube Music Explore
 * - SPOTIFY -> Native #121212 Spotify Browse Categories + New Releases
 */
@Composable
fun ExploreTabScreen(navController: NavController) {
    when (AppModePref.mode) {
        AppMode.HUB -> HubExploreScreen(navController)
        AppMode.YTM -> YtmExploreScreen(navController)
        AppMode.SPOTIFY -> SpotifyExploreScreen(navController)
    }
}

/**
 * Screen 05: Orpheus Hub Explore.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HubExploreScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by DualHomeRepository.exploreState.collectAsState()
    val account by AccountRepository.status.collectAsState()
    var chartSource by remember(account.spotifyConnected, account.ytmConnected) {
        mutableStateOf(
            when {
                account.spotifyConnected -> ServiceSource.SPOTIFY
                account.ytmConnected -> ServiceSource.YTM
                else -> ServiceSource.SPOTIFY
            },
        )
    }
    var refreshing by remember { mutableStateOf(false) }
    var aiPromptSeed by remember { mutableStateOf<String?>(null) }
    var showYtmLogin by remember { mutableStateOf(false) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    val listState = rememberLazyListState()

    val spotifyReady by MyspotiRuntime.api.ready.collectAsState()
    var spotifyReadyRetried by remember(account.spotifyConnected, account.ytmConnected) { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        ProfileCache.ensure(context)
    }
    LaunchedEffect(account.spotifyConnected, account.ytmConnected) {
        DualHomeRepository.loadExplore(force = false)
    }
    LaunchedEffect(spotifyReady, account.spotifyConnected, account.ytmConnected, state.loading) {
        if (spotifyReady && account.spotifyConnected && !spotifyReadyRetried) {
            val cur = DualHomeRepository.exploreState.value
            if (!cur.loading && cur.spotifyCategories.isEmpty() && cur.spotifyCharts.isEmpty()) {
                spotifyReadyRetried = true
                DualHomeRepository.loadExplore(force = false)
            }
        }
    }

    AiDjLaunchHost(
        open = aiPromptSeed != null,
        navController = navController,
        initialPrompt = aiPromptSeed.orEmpty(),
        onDismiss = { aiPromptSeed = null },
    )
    if (showYtmLogin) {
        YtmSignInDialog(onDismiss = { showYtmLogin = false })
    }
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            scope.launch {
                refreshing = true
                try {
                    DualHomeRepository.loadExplore(force = true)
                } finally {
                    refreshing = false
                }
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.Background),
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = bottomBarsSpace() + 16.dp),
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusColors.Background),
        ) {
            item(key = "header") {
                val initial = ProfileCache.name?.trim()?.firstOrNull()?.uppercase()
                    ?: account.ytmUser?.trim()?.firstOrNull()?.uppercase()
                    ?: "M"
                OrpheusHeader(
                    title = "Обзор",
                    avatarUrl = ProfileCache.imageUrl,
                    initial = initial,
                    onAvatarClick = { navController.navigate(Routes.Settings.route) },
                )
            }

            if (state.newReleases.isNotEmpty()) {
                val mixedReleases = hasMixedServices(state.newReleases.map { it.service })
                val singleReleaseService = if (mixedReleases) null else state.newReleases.first().service
                item(key = "releases-hdr") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
                    ) {
                        Text("Новые релизы", color = OrpheusColors.TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (singleReleaseService != null) {
                                ServiceInlineIcon(service = singleReleaseService, size = 14.dp)
                            }
                            Text(
                                text = "Все ›",
                                color = OrpheusColors.TextSecondary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clickable { navController.navigate(allRecsRoute("releases")) }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                item(key = "releases-row") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(state.newReleases.take(20), key = { "${it.service}:${it.uri.ifBlank { it.id }}" }) { card ->
                            Column(
                                modifier = Modifier
                                    .width(132.dp)
                                    .pressable(0.97f) { YtmPlayback.openRecCard(navController, card) },
                            ) {
                                DualCoverBox(
                                    coverUri = card.coverUri,
                                    fallbackColorArgb = card.fallbackColorArgb,
                                    fallbackTitle = card.title,
                                    cornerRadius = 14.dp,
                                    modifier = Modifier.size(132.dp),
                                    badge = if (mixedReleases) {
                                        { ServiceCornerBadge(card.service) }
                                    } else {
                                        null
                                    },
                                )
                                Spacer(Modifier.height(7.dp))
                                Text(card.title, color = OrpheusColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(card.subtitle, color = OrpheusColors.TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            item(key = "charts-hdr") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                ) {
                    Text(
                        text = "Чарты сейчас",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    ChartsServiceSwitch(
                        selected = chartSource,
                        onSelect = { chartSource = it },
                    )
                }
            }
            item(key = "charts-card") {
                val rawCharts = if (chartSource == ServiceSource.SPOTIFY) state.spotifyCharts else state.ytmCharts
                val activeCharts = remember(chartSource, rawCharts) {
                    buildOrderedCharts(rawCharts, chartSource)
                }
                val isConnected = if (chartSource == ServiceSource.SPOTIFY) account.spotifyConnected else account.ytmConnected
                val chartsHdrIndex = 1 + if (state.newReleases.isNotEmpty()) 2 else 0
                ChartsCardBox(
                    charts = activeCharts,
                    service = chartSource,
                    connected = isConnected,
                    loading = state.loading,
                    onConnect = {
                        if (chartSource == ServiceSource.YTM) showYtmLogin = true
                        else navController.navigate(Routes.Settings.route)
                    },
                    onRetry = {
                        scope.launch { DualHomeRepository.loadExplore(force = true) }
                    },
                    onPlay = { track ->
                        YtmPlayback.playDualTrack(
                            track = track.track,
                            queue = activeCharts.map { it.track },
                            contextName = if (chartSource == ServiceSource.SPOTIFY) "Чарты Spotify" else "Чарты YT Music",
                        )
                    },
                    onTrackMenu = { row ->
                        menuSong = DualCatalogService.toSongsModel(row.track)
                    },
                    onCollapse = {
                        if (listState.firstVisibleItemIndex > chartsHdrIndex) {
                            scope.launch { listState.animateScrollToItem(chartsHdrIndex) }
                        }
                    },
                )
            }

            if (state.moods.isNotEmpty()) {
                item(key = "moods-hdr") {
                    SectionHeaderRow(
                        title = "Настроения и жанры",
                        actionLabel = "Все ›",
                        onAction = { navController.navigate(allRecsRoute("categories")) },
                    )
                }
                item(key = "moods-flow") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                    ) {
                        state.moods.take(20).chunked(2).forEach { pair ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                pair.forEach { mood ->
                                    MoodGenreCard(
                                        mood = mood,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        navController.navigate(categoryRoute(mood))
                                    }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            val exploreVideos = state.videosAndLives.ifEmpty {
                state.exploreShelves.flatMap { it.videos }.distinctBy { it.videoId }
            }
            if (account.ytmConnected || exploreVideos.isNotEmpty()) {
                val mixedVideos = hasMixedServices(exploreVideos.map { it.service })
                item(key = "videos-hdr") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                    ) {
                        Text(
                            text = "Клипы и лайвы",
                            color = OrpheusColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.2).sp,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ServiceInlineIcon(service = ServiceSource.YTM, size = 14.dp)
                            if (exploreVideos.isNotEmpty()) {
                                Text(
                                    text = "Все ›",
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clickable { navController.navigate(allRecsRoute("videos")) }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
                if (exploreVideos.isNotEmpty()) {
                    item(key = "videos-row") {
                        VideosShelf16x9(
                            videos = exploreVideos.take(14),
                            showCornerBadge = mixedVideos,
                            cornerRadius = 14.dp,
                            onClick = { YtmPlayback.playVideo(it) },
                        )
                    }
                } else {
                    item(key = "videos-empty") {
                        Text(
                            text = if (state.loading) {
                                "Подбираем клипы и выступления из YouTube Music…"
                            } else {
                                "Клипы и лайвы пока недоступны"
                            },
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    }
                }
            }

            item(key = "explore-samples-cta") {
                ExploreSamplesQuickCard(
                    ytmConnected = account.ytmConnected,
                    onClick = {
                        if (account.ytmConnected) navController.navigate(Routes.Samples.route)
                        else showYtmLogin = true
                    },
                )
            }

            item(key = "explore-ai-dj-cta") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 12.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(OrpheusColors.SurfaceElevated)
                        .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
                        .pressable(0.98f) { aiPromptSeed = "" }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        AiWaveformGlyph(color = OrpheusColors.AccentCoral)
                        Column {
                            Text(
                                text = "✨ Собрать микс с ИИ DJ",
                                color = OrpheusColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Персональный поток по настроению или жанру",
                                color = OrpheusColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Text(
                        text = "Открыть ›",
                        color = OrpheusColors.AccentCoral,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (state.exploreShelves.isNotEmpty()) {
                items(state.exploreShelves, key = { "explore-${it.service}-${it.id}" }) { section ->
                    ShelfSection(
                        section = section,
                        style = ShelfStyle.HUB,
                        headerAction = {
                            ServiceInlineIcon(service = section.service, size = 15.dp)
                        },
                        onCardClick = { YtmPlayback.openRecCard(navController, it) },
                        onTrackClick = { track ->
                            YtmPlayback.playDualTrack(track, section.tracks, contextName = section.title)
                        },
                        onTrackMenu = { track -> menuSong = DualCatalogService.toSongsModel(track) },
                        onVideoClick = { YtmPlayback.playVideo(it) },
                    )
                }
            } else if (!state.loading && state.newReleases.isEmpty() && (account.spotifyConnected || account.ytmConnected)) {
                item(key = "explore-retry") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 18.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(OrpheusColors.Surface)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = "Не удалось загрузить подборки",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 13.sp,
                        )
                        Text(
                            text = "Повторить",
                            color = OrpheusColors.AccentCoral,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    scope.launch { DualHomeRepository.loadExplore(force = true) }
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExploreSamplesQuickCard(
    ytmConnected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF1A1318))
            .border(1.dp, OrpheusColors.YouTubeMusicBrand.copy(alpha = 0.30f), RoundedCornerShape(16.dp))
            .pressable(0.98f, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(OrpheusColors.YouTubeMusicBrand.copy(alpha = 0.16f)),
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Samples",
                    tint = OrpheusColors.YouTubeMusicBrand,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Samples",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    ServiceInlineIcon(service = ServiceSource.YTM, size = 12.dp)
                }
                Text(
                    text = if (ytmConnected) {
                        "Вертикальная лента коротких клипов и новых открытий"
                    } else {
                        "Подключите YouTube Music для ленты Samples"
                    },
                    color = OrpheusColors.TextSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (ytmConnected) "Открыть ›" else "Войти ›",
            color = OrpheusColors.YouTubeMusicBrand,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
internal fun MoodGenreCard(
    mood: MoodItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tint = Color(mood.colorArgb)
    Box(
        modifier = modifier
            .height(64.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(OrpheusColors.Surface)
            .background(Brush.horizontalGradient(listOf(tint.copy(alpha = 0.55f), tint.copy(alpha = 0.20f))))
            .pressable(0.97f, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .offset(x = 14.dp, y = 10.dp)
                .size(46.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.35f)),
        )
        Text(
            text = mood.title,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 14.dp, end = 30.dp),
        )
    }
}

@Composable
internal fun MoodPillChip(mood: MoodItem, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(OrpheusColors.Surface)
            .pressable(0.96f, onClick = onClick)
            .padding(start = 10.dp, end = 12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(Color(mood.colorArgb)),
        )
        Text(
            text = mood.title,
            color = OrpheusColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
internal fun ChartsServiceSwitch(
    selected: ServiceSource,
    onSelect: (ServiceSource) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(13.dp))
            .background(OrpheusColors.Surface)
            .padding(3.dp),
    ) {
        listOf(ServiceSource.SPOTIFY to "Spotify", ServiceSource.YTM to "YT Music").forEach { (svc, label) ->
            val active = selected == svc
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) OrpheusColors.SurfaceMuted else Color.Transparent)
                    .clickable { onSelect(svc) }
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            ) {
                ServiceInlineIcon(service = svc, size = 14.dp)
                Text(
                    text = label,
                    color = if (active) OrpheusColors.TextPrimary else OrpheusColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

internal fun buildOrderedCharts(charts: List<ChartTrack>, service: ServiceSource): List<ChartTrack> =
    charts
        .asSequence()
        .filter { it.track.service == service }
        .distinctBy { it.track.uri.ifBlank { it.track.id } }
        .mapIndexed { idx, row -> row.copy(rank = idx + 1) }
        .toList()

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ChartsCardBox(
    charts: List<ChartTrack>,
    service: ServiceSource,
    connected: Boolean,
    loading: Boolean,
    onConnect: () -> Unit,
    onRetry: () -> Unit,
    onPlay: (ChartTrack) -> Unit,
    onTrackMenu: (ChartTrack) -> Unit,
    onCollapse: () -> Unit = {},
) {
    var expanded by remember(service) { mutableStateOf(false) }
    val all = remember(charts, service) { buildOrderedCharts(charts, service) }
    val showingRows = connected && all.isNotEmpty()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .then(
                if (showingRows) {
                    Modifier
                } else {
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(OrpheusColors.Surface)
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                },
            ),
    ) {
        when {
            !connected -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onConnect)
                        .padding(vertical = 12.dp),
                ) {
                    Text(
                        text = if (service == ServiceSource.SPOTIFY) "Подключите Spotify для чартов" else "Подключите YT Music для чартов",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "Войти ›",
                        color = OrpheusColors.AccentCoral,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            charts.isEmpty() && loading -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = OrpheusColors.AccentCoral,
                    )
                    Text(
                        text = "Чарты загружаются…",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                }
            }
            charts.isEmpty() -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                ) {
                    Text(
                        text = "Чарты сейчас недоступны",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                    Text(
                        text = "Обновить",
                        color = OrpheusColors.AccentCoral,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onRetry)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            else -> {
                val shown = if (expanded || all.size <= 3) all else all.take(3)
                shown.forEachIndexed { idx, row ->
                    val chartSong = remember(row.track) { DualCatalogService.toSongsModel(row.track) }
                    SwipeToQueue(
                        song = chartSong,
                        rightOnly = true,
                        rowBackground = OrpheusColors.Background,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onPlay(row) }
                                .padding(vertical = 7.dp),
                        ) {
                            Text(
                                text = row.rank.toString(),
                                color = if (row.rank == 1) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.widthIn(min = 24.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(OrpheusColors.SurfaceRaised),
                            ) {
                                if (row.track.coverUri.isNotBlank()) {
                                    GlideImage(
                                        transition = CrossFade,
                                        model = row.track.coverUri,
                                        contentDescription = row.track.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = row.track.title,
                                    color = OrpheusColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = row.track.artist,
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable { onTrackMenu(row) },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreHoriz,
                                    contentDescription = "Меню трека",
                                    tint = OrpheusColors.TextMuted,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                    if (idx < shown.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = OrpheusColors.Divider)
                    }
                }
                if (all.size > 3) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                val next = !expanded
                                expanded = next
                                if (!next) onCollapse()
                            },
                    ) {
                        Text(
                            text = if (expanded) "Свернуть" else "Показать все ${all.size}",
                            color = OrpheusColors.AccentCoral,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Native Spotify Explore screen (`#121212` / `#1DB954`) showing Spotify's browse categories
 * and New Releases without Orpheus re-theming.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun SpotifyExploreScreen(navController: NavController) {
    val categories by produceState<List<Category>>(emptyList()) {
        value = runCatching { MyspotiRuntime.api.home.categories() }
            .getOrDefault(emptyList())
            .filter { Features.PODCASTS || !it.title.contains("odcast", ignoreCase = true) }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground)
            .statusBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = "Обзор",
                color = AppText,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Новинки ›",
                color = AppAccent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { navController.navigate(Routes.NewReleases.route) },
            )
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomBarsSpace() + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(categories, key = { it.uri }) { cat ->
                val bgColor = remember(cat.color) {
                    runCatching {
                        val hex = cat.color?.trim()?.removePrefix("#")
                        if (!hex.isNullOrBlank()) Color(android.graphics.Color.parseColor("#$hex"))
                        else GridBackground
                    }.getOrDefault(GridBackground)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(86.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(bgColor)
                        .pressable(0.96f) { navController.navigate(categoryRoute(cat.uri, cat.title)) }
                        .padding(12.dp),
                ) {
                    Text(
                        text = cat.title,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    val img = cat.images.best(150)?.url
                    if (!img.isNullOrBlank()) {
                        Spacer(Modifier.width(6.dp))
                        GlideImage(
                            transition = CrossFade,
                            model = img,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(6.dp)),
                        )
                    }
                }
            }
        }
    }
}
