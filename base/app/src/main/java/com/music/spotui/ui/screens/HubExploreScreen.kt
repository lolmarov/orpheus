package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.Category
import app.myspoti.api.MediaKind
import app.myspoti.api.best
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.EntryContext
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.ChartTrack
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualHomeMerge
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.MoodItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.DualCoverBox
import com.music.spotui.ui.components.OrpheusHeader
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.ShelfSection
import com.music.spotui.ui.components.ShelfStyle
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SwipeToQueue
import com.music.spotui.ui.components.VideosShelf16x9
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.hasMixedServices
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.releaseCardItemKey
import com.music.spotui.ui.components.shelfCardCoverUrls
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.allRecsRoute
import com.music.spotui.ui.navigation.categoryRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusHubColors
import com.music.spotui.ui.theme.OrpheusHubRadii
import com.music.spotui.ui.theme.OrpheusHubSpacing
import com.music.spotui.ui.theme.OrpheusHubTypography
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
    val samplesState by DualHomeRepository.samplesState.collectAsState()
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
    var showYtmLogin by remember { mutableStateOf(false) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    var showAllCategories by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val exploreCoverRows = remember(state.newReleases, state.videosAndLives, state.exploreShelves) {
        buildList {
            if (state.newReleases.isNotEmpty()) {
                add("releases-row" to state.newReleases.take(8).map { it.coverUri }.filter { it.isNotBlank() })
            }
            val videos = state.videosAndLives.ifEmpty {
                state.exploreShelves.flatMap { it.videos }.distinctBy { it.videoId }
            }
            if (videos.isNotEmpty()) {
                add("videos-row" to videos.take(8).map { it.thumbnailUrl }.filter { it.isNotBlank() })
            }
            state.exploreShelves.forEach { section ->
                add("explore-${section.service}-${section.id}" to section.leadingCovers())
            }
        }
    }
    WarmShelfCovers(listState, exploreCoverRows, screen = "explore")
    val samplePosters = remember(samplesState.items, account.ytmConnected) {
        if (!account.ytmConnected) emptyList()
        else samplesState.items.map { it.thumbnailUrl.trim() }.filter { it.isNotBlank() }.distinct().take(3)
    }

    val allCategories = remember(state) {
        state.allCategories.ifEmpty { DualHomeMerge.allExploreCategories(state) }
    }
    val dailySix = remember(state, allCategories) {
        state.dailySixCategories.ifEmpty {
            allCategories.take(6).ifEmpty { state.moods.take(6) }
        }
    }

    if (showAllCategories) {
        BackHandler { showAllCategories = false }
        HubAllCategoriesView(
            categories = allCategories,
            isPartialCatalog = state.isPartialCatalog,
            onBack = { showAllCategories = false },
            onSelectCategory = { mood ->
                navController.navigate(categoryRoute(mood))
            },
        )
        return
    }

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

    fun openExploreCard(card: DualRecCard) {
        if (card.kind == MediaKind.TRACK) SongPlayer.setEntryContext(EntryContext.EXPLORE)
        YtmPlayback.openRecCard(navController, card)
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
            .background(OrpheusColors.Background)
            .statusBarsPadding(),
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
                    applyStatusBarsPadding = false,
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
                        Text(
                            text = "Новые релизы",
                            color = OrpheusColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        )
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
                    val releasesRowState = rememberLazyListState()
                    val releaseCards = remember(state.newReleases) { state.newReleases.take(20) }
                    val releaseKeys = remember(releaseCards) { releaseCards.map(::releaseCardItemKey) }
                    val releaseCoverUrls = remember(releaseCards) { shelfCardCoverUrls(releaseCards) }
                    // Same pixels as the tile's DualCoverBox(size(132.dp)) tile here, resolved under the same LocalDensity.
                    val releaseCoverSizePx = with(LocalDensity.current) { 132.dp.roundToPx() }
                    WarmRowCovers(releasesRowState, releaseKeys, releaseCoverUrls, releaseCoverSizePx, screen = "explore")
                    LazyRow(
                        state = releasesRowState,
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        itemsIndexed(releaseCards, key = { _, it -> releaseCardItemKey(it) }) { _, card ->
                            Column(
                                modifier = Modifier
                                    .width(132.dp)
                                    .pressable(0.97f) { openExploreCard(card) },
                            ) {
                                DualCoverBox(
                                    coverUri = card.coverUri,
                                    fallbackColorArgb = card.fallbackColorArgb,
                                    fallbackTitle = card.title,
                                    cornerRadius = OrpheusHubRadii.Cover,
                                    modifier = Modifier.size(132.dp),
                                    badge = null,
                                )
                                Spacer(Modifier.height(7.dp))
                                Text(card.title, color = OrpheusHubColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    if (mixedReleases) {
                                        ServiceInlineIcon(service = card.service, size = 11.dp)
                                    }
                                    Text(
                                        card.subtitle,
                                        color = OrpheusHubColors.TextSecondary,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "charts-hdr") {
                ChartsHeaderRow(
                    selected = chartSource,
                    onSelect = { chartSource = it },
                )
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
                        SongPlayer.setEntryContext(EntryContext.EXPLORE)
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

            if (dailySix.isNotEmpty()) {
                item(key = "moods-hdr") {
                    SectionHeaderRow(
                        title = "Настроения и жанры",
                        actionLabel = allCategoriesActionLabel(
                            totalCount = allCategories.size,
                            isPartialCatalog = state.isPartialCatalog,
                        ),
                        actionColor = OrpheusHubColors.Coral,
                        onAction = { showAllCategories = true },
                    )
                }
                item(key = "moods-flow") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(OrpheusHubSpacing.GenreGridGap),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = OrpheusHubSpacing.HorizontalPadding),
                    ) {
                        dailySix.take(6).chunked(2).forEach { pair ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(OrpheusHubSpacing.GenreGridGap),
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        )
                        if (exploreVideos.isNotEmpty()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .widthIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { navController.navigate(allRecsRoute("videos")) }
                                    .padding(horizontal = 6.dp),
                            ) {
                                Text(
                                    text = "Все ›",
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                item(key = "videos-row") {
                    VideosShelf16x9(
                        videos = exploreVideos.take(14),
                        showCornerBadge = mixedVideos,
                        cornerRadius = 14.dp,
                        leadingSlot = if (account.ytmConnected) {
                            {
                                ExploreSamplesStackTile(
                                    posterUrls = samplePosters,
                                    onClick = { navController.navigate(Routes.Samples.route) },
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            SongPlayer.setEntryContext(EntryContext.EXPLORE)
                            YtmPlayback.playVideo(it)
                        },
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
                        onCardClick = ::openExploreCard,
                        onTrackClick = { track ->
                            SongPlayer.setEntryContext(EntryContext.EXPLORE)
                            YtmPlayback.playDualTrack(track, section.tracks, contextName = section.title)
                        },
                        onTrackMenu = { track -> menuSong = DualCatalogService.toSongsModel(track) },
                        onVideoClick = {
                            SongPlayer.setEntryContext(EntryContext.EXPLORE)
                            YtmPlayback.playVideo(it)
                        },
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
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    scope.launch { DualHomeRepository.loadExplore(force = true) }
                                }
                                .padding(horizontal = 10.dp),
                        ) {
                            Text(
                                text = "Повторить",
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
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ExploreSamplesStackTile(
    posterUrls: List<String>,
    onClick: () -> Unit,
) {
    val posterPxW = with(LocalDensity.current) { 84.dp.roundToPx() }
    val posterPxH = with(LocalDensity.current) { 120.dp.roundToPx() }
    val fontScale = LocalDensity.current.fontScale
    val tileWidth = if (fontScale > 1.25f) 110.dp else 96.dp
    Column(
        modifier = Modifier
            .width(tileWidth)
            .testTag("explore_samples_tile")
            .pressable(0.97f, onClick = onClick)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Samples, открыть короткие клипы YouTube Music"
            },
    ) {
        Box(
            modifier = Modifier
                .width(96.dp)
                .height(120.dp),
        ) {
            // Back card (3rd layer)
            SampleStackLayer(
                url = posterUrls.getOrNull(2),
                fallbackBrush = Brush.linearGradient(
                    colors = listOf(Color(0xFF3E1C35), Color(0xFF1C1628)),
                ),
                widthPx = posterPxW,
                heightPx = posterPxH,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 17.dp, top = 12.dp, bottom = 12.dp),
            )
            // Middle card (2nd layer)
            SampleStackLayer(
                url = posterUrls.getOrNull(1),
                fallbackBrush = Brush.linearGradient(
                    colors = listOf(Color(0xFF5A1F38), Color(0xFF211626)),
                ),
                widthPx = posterPxW,
                heightPx = posterPxH,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 8.dp, end = 7.dp, top = 6.dp, bottom = 6.dp),
            )
            // Front card (1st layer / main face)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(end = 14.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF7D2448), Color(0xFF2B122C), Color(0xFF181420)),
                        ),
                    ),
            ) {
                val frontUrl = posterUrls.getOrNull(0)
                if (!frontUrl.isNullOrBlank()) {
                    GlideImage(
                        transition = CrossFade,
                        model = frontUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = { builder ->
                            builder.override(posterPxW, posterPxH)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    Color(0x55FF476A),
                                    Color(0x38310F2C),
                                    Color(0x78181420),
                                ),
                            ),
                        ),
                )
                SamplesStackMark(modifier = Modifier.size(30.dp))
            }
        }
        Spacer(Modifier.height(7.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Samples",
                color = OrpheusColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            ServiceInlineIcon(service = ServiceSource.YTM, size = 13.dp)
        }
        Text(
            text = "Лента клипов",
            color = OrpheusColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun SampleStackLayer(
    url: String?,
    fallbackBrush: Brush,
    widthPx: Int,
    heightPx: Int,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .background(fallbackBrush),
    ) {
        if (!url.isNullOrBlank()) {
            GlideImage(
                transition = CrossFade,
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = { builder ->
                    builder.override(widthPx, heightPx)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x40090611)),
        )
    }
}

@Composable
private fun SamplesStackMark(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sx = size.width / 36f
        val sy = size.height / 36f
        val strokeW = 2.8f * ((sx + sy) / 2f)
        // Subtle shadow backdrop bars + play glyph
        drawLine(
            color = Color(0x66090611),
            start = Offset(5f * sx, 11f * sy),
            end = Offset(5f * sx, 27f * sy),
            strokeWidth = strokeW + 1.5f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color(0x66090611),
            start = Offset(10f * sx, 7f * sy),
            end = Offset(10f * sx, 31f * sy),
            strokeWidth = strokeW + 1.5f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color.White,
            start = Offset(5f * sx, 10f * sy),
            end = Offset(5f * sx, 26f * sy),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color.White,
            start = Offset(10f * sx, 6f * sy),
            end = Offset(10f * sx, 30f * sy),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
        val playPath = Path().apply {
            moveTo(15.2f * sx, 6.2f * sy)
            quadraticTo(15.2f * sx, 3.8f * sy, 18f * sx, 5.1f * sy)
            lineTo(32.5f * sx, 16.3f * sy)
            quadraticTo(34.5f * sx, 18f * sy, 32.5f * sx, 19.7f * sy)
            lineTo(18f * sx, 30.9f * sy)
            quadraticTo(15.2f * sx, 32.2f * sy, 15.2f * sx, 29.8f * sy)
            close()
        }
        drawPath(path = playPath, color = Color.White)
    }
}

internal enum class GenreGlyphKind {
    EQUALIZER,
    GUITAR,
    CASSETTE,
    SYNTH_SUN,
    HEADPHONES,
    HORIZON,
    CALM_WAVES,
}

internal data class GenreVisual(
    val background: Color,
    val accent: Color,
    val glyphKind: GenreGlyphKind,
)

private val VariantAPalette = listOf(
    Color(0xFF33205A) to Color(0xFFC197FF), // 0: Equalizer (Электроника)
    Color(0xFF123D34) to Color(0xFF6DE6BA), // 1: Guitar (Инди-рок)
    Color(0xFF172F5B) to Color(0xFF8ABBFF), // 2: Cassette (Лоу-фай)
    Color(0xFF541E39) to Color(0xFFFF8DA9), // 3: Synth Sun (Синтвейв)
    Color(0xFF45311D) to Color(0xFFFFC57D), // 4: Headphones (Фокус)
    Color(0xFF153848) to Color(0xFF79D9EE), // 5: Horizon (Чилл)
)

internal fun allCategoriesActionLabel(totalCount: Int, isPartialCatalog: Boolean): String =
    if (!isPartialCatalog && totalCount > 0) "Все $totalCount ›" else "Все ›"

internal fun filterAllCategories(categories: List<MoodItem>, query: String): List<MoodItem> {
    val needle = query.trim().lowercase().replace('ё', 'е')
    val filtered = if (needle.isEmpty()) {
        categories
    } else {
        categories.filter { item ->
            item.title.lowercase().replace('ё', 'е').contains(needle) ||
                item.query.lowercase().replace('ё', 'е').contains(needle)
        }
    }
    return filtered.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
}

/**
 * Deterministic Variant A visual resolver (genres.png & demo.html:71-79):
 * - Known genres get their matched Variant A musical glyph & stable palette pair.
 * - Unknown genres get a calm Variant B geometric wave fallback with deterministic stable color.
 */
internal fun resolveGenreVisual(title: String, query: String = ""): GenreVisual {
    val norm = "${title.trim()} ${query.trim()}".lowercase().replace('ё', 'е')
    fun hasAny(vararg keys: String): Boolean = keys.any { norm.contains(it) }

    val matchedIdx: Int? = when {
        hasAny("синтвейв", "synthwave", "синт", "synth", "энерг", "energy", "тренир", "workout", "спорт", "party", "вечерин", "драйв", "латин", "latin", "саундтрек", "soundtrack", "ost", "аниме", "anime", "игр", "gaming", "техно", "techno") -> 3
        hasAny("инди", "indie", "рок", "rock", "метал", "metal", "панк", "punk", "альтернатив", "alternative", "диско", "disco", "фолк", "folk", "гранж", "grunge", "гитар", "guitar") -> 1
        hasAny("электрон", "electronic", "edm", "dance", "танцев", "хаус", "house", "транс", "trance", "dnb", "drum", "ритм-н-блюз", "r&b", "rnb", "клуб", "club") -> 0
        hasAny("лоу-фай", "лоу фай", "lo-fi", "lofi", "хип-хоп", "hip-hop", "hip hop", "рэп", "rap", "поп", "pop", "ретро", "retro", "80", "90", "2000", "фанк", "funk", "k-pop", "kpop", "хиты", "hits") -> 2
        hasAny("фокус", "focus", "учеб", "study", "работ", "work", "классик", "classical", "джаз", "jazz", "блюз", "blues", "акустик", "acoustic", "инструментал", "instrumental", "пианин", "piano") -> 4
        hasAny("чилл", "chill", "соул", "soul", "сон", "sleep", "релакс", "relax", "амбиент", "ambient", "спокойн", "calm", "отдых", "кантри", "country", "регги", "reggae", "романт", "romance", "вечер", "night", "дорог", "commute") -> 5
        else -> null
    }

    if (matchedIdx != null) {
        val (bg, accent) = VariantAPalette[matchedIdx]
        val glyph = when (matchedIdx) {
            0 -> GenreGlyphKind.EQUALIZER
            1 -> GenreGlyphKind.GUITAR
            2 -> GenreGlyphKind.CASSETTE
            3 -> GenreGlyphKind.SYNTH_SUN
            4 -> GenreGlyphKind.HEADPHONES
            else -> GenreGlyphKind.HORIZON
        }
        return GenreVisual(background = bg, accent = accent, glyphKind = glyph)
    }

    // Stable FNV-1a hash on normalized title so unknown genres keep the same calm palette across launches.
    var h = 2166136261L
    val key = title.trim().lowercase().replace('ё', 'е')
    for (ch in key) {
        h = (h xor ch.code.toLong()) * 16777619L and 0xffffffffL
    }
    val idx = (h % VariantAPalette.size).toInt().let { if (it < 0) it + VariantAPalette.size else it }
    val (bg, accent) = VariantAPalette[idx]
    return GenreVisual(background = bg, accent = accent, glyphKind = GenreGlyphKind.CALM_WAVES)
}

@Composable
internal fun HubAllCategoriesView(
    categories: List<MoodItem>,
    isPartialCatalog: Boolean,
    onBack: () -> Unit,
    onSelectCategory: (MoodItem) -> Unit,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filtered = remember(categories, searchQuery) {
        filterAllCategories(categories, searchQuery)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusHubColors.Background)
            .statusBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = OrpheusHubSpacing.HorizontalPadding, top = 8.dp, bottom = 8.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(OrpheusHubSpacing.MinTouchTarget)
                    .clip(CircleShape)
                    .clickable(onClick = onBack),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Назад",
                    tint = OrpheusHubColors.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = "Все категории",
                color = OrpheusHubColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                modifier = Modifier.weight(1f),
            )
            if (!isPartialCatalog && categories.isNotEmpty()) {
                Text(
                    text = "${categories.size}",
                    color = OrpheusHubColors.TextSecondary,
                    style = OrpheusHubTypography.TabularMeta,
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OrpheusHubSpacing.HorizontalPadding, vertical = 6.dp)
                .heightIn(min = OrpheusHubSpacing.MinTouchTarget)
                .clip(RoundedCornerShape(OrpheusHubRadii.Action))
                .background(OrpheusHubColors.SearchFieldBg)
                .padding(horizontal = 14.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = OrpheusHubColors.TextMuted,
                modifier = Modifier.size(18.dp),
            )
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.weight(1f),
            ) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = "Поиск жанра или настроения",
                        color = OrpheusHubColors.TextMuted,
                        fontSize = 14.sp,
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    cursorBrush = SolidColor(OrpheusHubColors.Coral),
                    textStyle = TextStyle(
                        fontFamily = AppSans,
                        color = OrpheusHubColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("all_categories_search_input"),
                )
            }
            if (searchQuery.isNotEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable { searchQuery = "" },
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Очистить поиск",
                        tint = OrpheusHubColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
            ) {
                Text(
                    text = if (searchQuery.isNotBlank()) {
                        "Ничего не найдено по запросу «${searchQuery.trim()}»"
                    } else {
                        "Категории появятся после загрузки «Обзор»"
                    },
                    color = OrpheusHubColors.TextSecondary,
                    fontSize = 14.sp,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(
                    start = OrpheusHubSpacing.HorizontalPadding,
                    end = OrpheusHubSpacing.HorizontalPadding,
                    top = 8.dp,
                    bottom = bottomBarsSpace() + 16.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(OrpheusHubSpacing.GenreGridGap),
                verticalArrangement = Arrangement.spacedBy(OrpheusHubSpacing.GenreGridGap),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    filtered,
                    key = { "${it.title}:${it.spotifyCategoryUri.orEmpty()}:${it.browseId.orEmpty()}" },
                ) { mood ->
                    MoodGenreCard(
                        mood = mood,
                        onClick = { onSelectCategory(mood) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun ChartsHeaderRow(
    selected: ServiceSource,
    onSelect: (ServiceSource) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 24.dp, top = 22.dp, bottom = 12.dp),
    ) {
        val stackSwitchBelow = maxWidth <= 300.dp // <= 340dp viewport minus 40dp horizontal padding
        if (stackSwitchBelow) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("charts_header_stacked"),
            ) {
                Text(
                    text = "Чарты сейчас",
                    color = OrpheusHubColors.TextPrimary,
                    style = OrpheusHubTypography.SectionTitle,
                )
                ChartsServiceSwitch(
                    selected = selected,
                    onSelect = onSelect,
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("charts_header_inline"),
            ) {
                Text(
                    text = "Чарты сейчас",
                    color = OrpheusHubColors.TextPrimary,
                    style = OrpheusHubTypography.SectionTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ChartsServiceSwitch(
                    selected = selected,
                    onSelect = onSelect,
                )
            }
        }
    }
}

@Composable
internal fun MoodGenreCard(
    mood: MoodItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val visual = remember(mood.title, mood.query) { resolveGenreVisual(mood.title, mood.query) }
    val dropGlyph = LocalDensity.current.fontScale >= 1.3f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(OrpheusHubRadii.GenreTile))
            .background(visual.background)
            .pressable(0.97f, onClick = onClick),
    ) {
        val narrow = maxWidth < 148.dp
        val startPad = if (narrow) 10.dp else 11.dp
        val endPad = if (dropGlyph) 12.dp else if (narrow) 5.dp else 6.dp
        val textGap = if (dropGlyph) 0.dp else if (narrow) 3.dp else 4.dp
        val glyphW = if (narrow) 30.dp else 36.dp
        val glyphH = if (narrow) 36.dp else 42.dp
        val titleSize = if (narrow) 12.5.sp else 13.5.sp
        val titleLineHeight = if (narrow) 16.sp else 17.5.sp

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(start = startPad, end = endPad, top = 8.dp, bottom = 8.dp),
        ) {
            Text(
                text = mood.title,
                color = OrpheusHubColors.TextPrimary,
                fontSize = titleSize,
                lineHeight = titleLineHeight,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.35).sp,
                maxLines = if (dropGlyph) 3 else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = textGap),
            )
            if (!dropGlyph) {
                GenreGlyphCanvas(
                    kind = visual.glyphKind,
                    tint = visual.accent,
                    modifier = Modifier
                        .size(width = glyphW, height = glyphH)
                        .testTag("genre_tile_glyph"),
                )
            }
        }
    }
}

@Composable
private fun GenreGlyphCanvas(
    kind: GenreGlyphKind,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sx = size.width / 56f
        val sy = size.height / 64f
        val baseStroke = Stroke(
            width = 2.4.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        when (kind) {
            GenreGlyphKind.EQUALIZER -> {
                val halfHeights = listOf(6f, 13f, 22f, 10f, 17f, 7f, 12f)
                val eqStroke = 3.2.dp.toPx()
                halfHeights.forEachIndexed { i, half ->
                    val x = (7f + i * 7f) * sx
                    val yTop = (34f - half) * sy
                    val yBot = (34f + half) * sy
                    drawLine(
                        color = tint,
                        start = Offset(x, yTop),
                        end = Offset(x, yBot),
                        strokeWidth = eqStroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
            GenreGlyphKind.GUITAR -> {
                rotate(degrees = 35f, pivot = Offset(28f * sx, 34f * sy)) {
                    // Neck
                    val neck = Path().apply {
                        moveTo(26f * sx, 27f * sy)
                        lineTo(26f * sx, 4f * sy)
                        lineTo(31f * sx, 4f * sy)
                        lineTo(31f * sx, 27f * sy)
                    }
                    drawPath(neck, color = tint, style = baseStroke)
                    // Guitar body silhouette
                    val body = Path().apply {
                        moveTo(25f * sx, 27f * sy)
                        quadraticTo(15f * sx, 21f * sy, 15f * sx, 32f * sy)
                        quadraticTo(18f * sx, 38f * sy, 11f * sx, 41f * sy)
                        arcTo(
                            rect = Rect(11f * sx, 34f * sy, 45f * sx, 56f * sy),
                            startAngleDegrees = 175f,
                            sweepAngleDegrees = -170f,
                            forceMoveTo = false,
                        )
                        quadraticTo(39f * sx, 37f * sy, 41f * sx, 32f * sy)
                        quadraticTo(41f * sx, 21f * sy, 32f * sx, 27f * sy)
                    }
                    drawPath(body, color = tint, style = baseStroke)
                    drawLine(
                        color = tint,
                        start = Offset(22f * sx, 48f * sy),
                        end = Offset(33f * sx, 48f * sy),
                        strokeWidth = baseStroke.width,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(
                        color = tint,
                        radius = 4f * minOf(sx, sy),
                        center = Offset(28f * sx, 38f * sy),
                        style = baseStroke,
                    )
                }
            }
            GenreGlyphKind.CASSETTE -> {
                rotate(degrees = -12f, pivot = Offset(28f * sx, 32f * sy)) {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(4f * sx, 16f * sy),
                        size = Size(48f * sx, 33f * sy),
                        cornerRadius = CornerRadius(4f * sx, 4f * sy),
                        style = baseStroke,
                    )
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(10f * sx, 23f * sy),
                        size = Size(36f * sx, 13f * sy),
                        cornerRadius = CornerRadius(6f * sx, 6f * sy),
                        style = baseStroke,
                    )
                    drawCircle(color = tint, radius = 3f * minOf(sx, sy), center = Offset(17f * sx, 29.5f * sy), style = baseStroke)
                    drawCircle(color = tint, radius = 3f * minOf(sx, sy), center = Offset(39f * sx, 29.5f * sy), style = baseStroke)
                    val bottom = Path().apply {
                        moveTo(13f * sx, 48f * sy)
                        lineTo(16f * sx, 41f * sy)
                        lineTo(40f * sx, 41f * sy)
                        lineTo(43f * sx, 48f * sy)
                    }
                    drawPath(bottom, color = tint, style = baseStroke)
                }
            }
            GenreGlyphKind.SYNTH_SUN -> {
                drawArc(
                    color = tint,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(8f * sx, 13f * sy),
                    size = Size(38f * sx, 38f * sy),
                    style = baseStroke,
                )
                val lines = listOf(
                    Triple(15f, 20f, 39f),
                    Triple(11f, 26f, 43f),
                    Triple(5f, 34f, 50f),
                    Triple(10f, 40f, 45f),
                    Triple(17f, 46f, 38f),
                    Triple(24f, 52f, 32f),
                )
                lines.forEach { (x1, y, x2) ->
                    drawLine(
                        color = tint,
                        start = Offset(x1 * sx, y * sy),
                        end = Offset(x2 * sx, y * sy),
                        strokeWidth = baseStroke.width,
                        cap = StrokeCap.Round,
                    )
                }
            }
            GenreGlyphKind.HEADPHONES -> {
                drawArc(
                    color = tint,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(7f * sx, 11f * sy),
                    size = Size(40f * sx, 40f * sy),
                    style = baseStroke,
                )
                // Left earcup
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(7f * sx, 31f * sy),
                    size = Size(10f * sx, 19f * sy),
                    cornerRadius = CornerRadius(5f * sx, 5f * sy),
                    style = baseStroke,
                )
                // Right earcup
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(37f * sx, 31f * sy),
                    size = Size(10f * sx, 19f * sy),
                    cornerRadius = CornerRadius(5f * sx, 5f * sy),
                    style = baseStroke,
                )
                // Center acoustic bars
                drawLine(tint, Offset(23f * sx, 30f * sy), Offset(23f * sx, 40f * sy), baseStroke.width, StrokeCap.Round)
                drawLine(tint, Offset(30f * sx, 26f * sy), Offset(30f * sx, 44f * sy), baseStroke.width, StrokeCap.Round)
            }
            GenreGlyphKind.HORIZON -> {
                val dome = Path().apply {
                    moveTo(6f * sx, 38f * sy)
                    quadraticTo(12f * sx, 15f * sy, 29f * sx, 19f * sy)
                    quadraticTo(45f * sx, 23f * sy, 51f * sx, 38f * sy)
                }
                drawPath(dome, color = tint, style = baseStroke)
                drawLine(tint, Offset(7f * sx, 38f * sy), Offset(50f * sx, 38f * sy), baseStroke.width, StrokeCap.Round)
                drawLine(tint, Offset(12f * sx, 43f * sy), Offset(44f * sx, 43f * sy), baseStroke.width, StrokeCap.Round)
                drawLine(tint, Offset(18f * sx, 48f * sy), Offset(38f * sx, 48f * sy), baseStroke.width, StrokeCap.Round)
                // Rays
                drawLine(tint, Offset(29f * sx, 10f * sy), Offset(29f * sx, 14f * sy), baseStroke.width, StrokeCap.Round)
                drawLine(tint, Offset(7f * sx, 18f * sy), Offset(11f * sx, 22f * sy), baseStroke.width, StrokeCap.Round)
                drawLine(tint, Offset(48f * sx, 18f * sy), Offset(44f * sx, 22f * sy), baseStroke.width, StrokeCap.Round)
            }
            GenreGlyphKind.CALM_WAVES -> {
                // Calm Variant B fallback sound-wave arcs for unknown genres (genres.png right column).
                val waveStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                val radii = listOf(10f, 17f, 24f, 31f, 38f)
                val cx = 50f * sx
                val cy = 54f * sy
                radii.forEachIndexed { idx, r ->
                    val rx = r * sx
                    val ry = r * sy
                    drawArc(
                        color = tint.copy(alpha = 0.45f + idx * 0.11f),
                        startAngle = 180f,
                        sweepAngle = 90f,
                        useCenter = false,
                        topLeft = Offset(cx - rx, cy - ry),
                        size = Size(rx * 2f, ry * 2f),
                        style = waveStroke,
                    )
                }
            }
        }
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
            .padding(start = 8.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(OrpheusHubColors.Surface)
            .padding(3.dp),
    ) {
        listOf(ServiceSource.SPOTIFY to "Spotify", ServiceSource.YTM to "YT Music").forEach { (svc, label) ->
            val active = selected == svc
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) OrpheusHubColors.SurfaceRaised else Color.Transparent)
                    .clickable { onSelect(svc) }
                    .padding(horizontal = 7.dp, vertical = 4.dp),
            ) {
                ServiceInlineIcon(service = svc, size = 13.dp)
                Text(
                    text = label,
                    color = if (active) OrpheusHubColors.TextPrimary else OrpheusHubColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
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
            all.isEmpty() && loading -> {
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
            all.isEmpty() -> {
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
                                color = if (row.rank == 1) OrpheusHubColors.Coral else OrpheusHubColors.TextSecondary,
                                style = OrpheusHubTypography.TabularStat,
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
