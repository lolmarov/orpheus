package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Mood
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.MediaKind
import app.myspoti.api.best
import app.myspoti.ytmusic.YtmLibrarySnapshot
import com.music.spotui.data.entity.SongsModel
import androidx.compose.runtime.derivedStateOf
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.isYtmKey
import com.music.spotui.ui.components.DownloadBadge
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DoubleLikeRequest
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.MoodItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.YtmPlayback
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.di.rememberSaved
import com.music.spotui.ui.components.DoubleLikeHeartButton
import com.music.spotui.ui.components.DualCoverBox
import com.music.spotui.ui.components.LookSheet
import com.music.spotui.ui.components.OrpheusHeader
import com.music.spotui.ui.components.ShelfCardTile
import com.music.spotui.ui.components.ShelfSection
import com.music.spotui.ui.components.ShelfStyle
import com.music.spotui.ui.components.ShelfTrackRow
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.VideosShelf16x9
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.YouTubeMusicBadge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class YtmMoodChipUi(
    val label: String,
    val params: String? = null,
    val selectedFromApi: Boolean = false,
)

private val DefaultYtmMoodChips = listOf(
    YtmMoodChipUi("Энергия"),
    YtmMoodChipUi("Релакс"),
    YtmMoodChipUi("Тренировка"),
    YtmMoodChipUi("В дорогу"),
    YtmMoodChipUi("Фокус"),
)

/**
 * Native YouTube Music Home screen (FigCraft `08_Ytm_Native_Home`):
 * - Authentic YTM logo + "Music", header search icon & avatar
 * - Working mood chips reloading `FEmusic_home`
 * - Swipeable 4-row-per-column `HorizontalPager` "Быстрый выбор" with "Воспроизвести все" (no AI DJ)
 * - Compact 3-column "Послушайте снова" grid
 * - All remaining InnerTube shelves rendered dynamically in API order + infinite `continuation` loading
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtmHomeScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by DualHomeRepository.homeState.collectAsState()
    val account by AccountRepository.status.collectAsState()
    var selectedChip by rememberSaveable { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var showYtmLogin by remember { mutableStateOf(false) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(account.ytmConnected) {
        if (account.ytmConnected) DualHomeRepository.loadHome()
    }
    LaunchedEffect(Unit) {
        TabReselect.home.collect {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }

    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }
    if (showYtmLogin) {
        YtmSignInDialog(onDismiss = { showYtmLogin = false })
    }

    val chips = remember(state.ytmChips) {
        if (state.ytmChips.isNotEmpty()) {
            state.ytmChips.map { YtmMoodChipUi(it.title, it.params, it.selected) }
        } else {
            DefaultYtmMoodChips
        }
    }
    val showingChip = selectedChip != null && state.ytmActiveChipParams != null
    val activeQuickPicks = if (showingChip) state.ytmChipQuickPicks else state.ytmQuickPicks
    val activeListenAgain = if (showingChip) state.ytmChipListenAgain else state.ytmListenAgain
    val activeShelves = if (showingChip) state.ytmChipShelves else state.ytmShelves
    val activeVideos = if (showingChip) state.ytmChipVideos else state.ytmVideos
    val activeContinuation = if (showingChip) state.ytmChipContinuation else state.ytmContinuation

    val quickPickColumns = remember(activeQuickPicks) {
        YtmNativeLogic.quickPickColumns(activeQuickPicks, rowsPerColumn = 4)
    }
    val listenAgainCards = remember(activeListenAgain) { activeListenAgain }
    val dynamicShelves = remember(activeShelves, activeQuickPicks, activeListenAgain) {
        YtmNativeLogic.dynamicHomeShelves(activeShelves, activeQuickPicks, activeListenAgain)
    }

    val shouldPaginate by remember(activeContinuation, state.ytmLoadingMore) {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            YtmNativeLogic.shouldLoadMoreHome(
                lastVisibleIndex = lastVisible,
                totalItemsCount = info.totalItemsCount,
                continuation = activeContinuation,
                loadingMore = state.ytmLoadingMore,
            )
        }
    }
    LaunchedEffect(shouldPaginate, showingChip) {
        if (shouldPaginate) {
            DualHomeRepository.loadMoreYtmHome(forChip = showingChip)
        }
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            scope.launch {
                refreshing = true
                val activeParams = chips.firstOrNull { it.label == selectedChip }?.params
                DualHomeRepository.loadHome(force = true, ytmChipParams = activeParams)
                refreshing = false
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.YtmBackground),
    ) {
        LazyColumn(
            state = listState,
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
                    items(chips, key = { "${it.label}:${it.params.orEmpty()}" }) { chip ->
                        val active = if (selectedChip != null) selectedChip == chip.label else chip.selectedFromApi
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) Color.White else Color(0xFF181818))
                                .border(
                                    width = 1.dp,
                                    color = if (active) Color.White else Color(0xFF2D2D2D),
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    val deselect = active
                                    if (!deselect && chip.params.isNullOrBlank()) return@clickable
                                    selectedChip = if (deselect) null else chip.label
                                    scope.launch {
                                        if (deselect) {
                                            DualHomeRepository.clearYtmChip()
                                            if (state.ytmShelves.isEmpty()) {
                                                DualHomeRepository.loadHome()
                                            }
                                        } else {
                                            DualHomeRepository.loadHome(
                                                force = true,
                                                ytmChipParams = chip.params,
                                            )
                                        }
                                    }
                                }
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = chip.label,
                                color = if (active) Color(0xFF030303) else Color(0xFFF2F2F2),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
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

            if (showingChip && state.ytmChipLoading && activeQuickPicks.isEmpty() && dynamicShelves.isEmpty() && listenAgainCards.isEmpty()) {
                item(key = "ytm-chip-loading") {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                    ) {
                        CircularProgressIndicator(
                            color = Color.White.copy(alpha = 0.75f),
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }

            if (activeQuickPicks.isNotEmpty()) {
                item(key = "quick-picks-hdr") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 10.dp),
                    ) {
                        Text(
                            text = "Быстрый выбор",
                            color = Color.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(26.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .border(1.dp, Color(0xFF3D3D3D), RoundedCornerShape(13.dp))
                                .clickable {
                                    YtmPlayback.playDualTrack(
                                        track = activeQuickPicks.first(),
                                        queue = activeQuickPicks,
                                        contextName = "Быстрый выбор",
                                    )
                                }
                                .padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = "Воспроизвести все",
                                color = Color.White,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                item(key = "quick-picks-pager") {
                    val pagerState = rememberPagerState(pageCount = { quickPickColumns.size })
                    HorizontalPager(
                        state = pagerState,
                        contentPadding = PaddingValues(
                            start = 20.dp,
                            end = if (quickPickColumns.size > 1) 42.dp else 20.dp,
                        ),
                        pageSpacing = 14.dp,
                        beyondViewportPageCount = 1,
                        modifier = Modifier.fillMaxWidth(),
                    ) { pageIdx ->
                        val colTracks = quickPickColumns[pageIdx]
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            colTracks.forEach { track ->
                                ShelfTrackRow(
                                    track = track,
                                    style = ShelfStyle.YTM_NATIVE,
                                    onClick = {
                                        YtmPlayback.playDualTrack(
                                            track = track,
                                            queue = activeQuickPicks,
                                            contextName = "Быстрый выбор",
                                        )
                                    },
                                    onMenu = { menuSong = DualCatalogService.toSongsModel(track) },
                                )
                            }
                        }
                    }
                }
            }

            if (listenAgainCards.isNotEmpty()) {
                item(key = "listen-again-hdr") {
                    Text(
                        text = "Послушайте снова",
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp),
                    )
                }
                item(key = "listen-again-grid") {
                    val gridPages = remember(listenAgainCards) { listenAgainCards.chunked(6) }
                    if (gridPages.size == 1) {
                        YtmListenAgainGridPage(
                            cards = gridPages.first(),
                            onCardClick = { YtmPlayback.openRecCard(navController, it) },
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    } else {
                        val laPager = rememberPagerState(pageCount = { gridPages.size })
                        HorizontalPager(
                            state = laPager,
                            contentPadding = PaddingValues(start = 20.dp, end = 34.dp),
                            pageSpacing = 14.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) { idx ->
                            YtmListenAgainGridPage(
                                cards = gridPages[idx],
                                onCardClick = { YtmPlayback.openRecCard(navController, it) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            if (dynamicShelves.isNotEmpty()) {
                items(dynamicShelves, key = { it.id }) { section ->
                    ShelfSection(
                        section = section,
                        style = ShelfStyle.YTM_NATIVE,
                        onCardClick = { YtmPlayback.openRecCard(navController, it) },
                        onTrackClick = { track ->
                            YtmPlayback.playDualTrack(track, section.tracks, contextName = section.title)
                        },
                        onTrackMenu = { track -> menuSong = DualCatalogService.toSongsModel(track) },
                        onVideoClick = { YtmPlayback.playVideo(it) },
                    )
                }
            } else if (!(showingChip && state.ytmChipLoading)) {
                val fallbackMixes = (state.ytmShelf + state.mainRecommendations.filter { it.service == ServiceSource.YTM })
                    .distinctBy { it.uri.ifBlank { it.id } }
                if (fallbackMixes.isNotEmpty()) {
                    item(key = "fallback-mixes-hdr") {
                        Text(
                            text = "Миксы для вас",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                        )
                    }
                    item(key = "fallback-mixes-row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(fallbackMixes, key = { it.uri.ifBlank { it.id } }) { card ->
                                ShelfCardTile(card = card, style = ShelfStyle.YTM_NATIVE) {
                                    YtmPlayback.openRecCard(navController, card)
                                }
                            }
                        }
                    }
                }
                if (activeVideos.isNotEmpty() && !(showingChip && state.ytmChipLoading)) {
                    item(key = "fallback-clips-hdr") {
                        Text(
                            text = "Клипы и выступления",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                        )
                    }
                    item(key = "fallback-clips-row") {
                        VideosShelf16x9(
                            videos = activeVideos.take(12),
                            showCornerBadge = false,
                            cornerRadius = 8.dp,
                            onClick = { YtmPlayback.playVideo(it) },
                        )
                    }
                }
            }

            if (state.ytmLoadingMore) {
                item(key = "ytm-home-loading-more") {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                    ) {
                        CircularProgressIndicator(
                            color = Color.White.copy(alpha = 0.75f),
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun YtmListenAgainGridPage(
    cards: List<DualRecCard>,
    onCardClick: (DualRecCard) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember(cards) { cards.chunked(3) }
    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier,
    ) {
        rows.forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                row.forEach { card ->
                    val isArtist = card.kind == MediaKind.ARTIST
                    Column(
                        horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
                        modifier = Modifier
                            .weight(1f)
                            .pressable(0.96f) { onCardClick(card) },
                    ) {
                        DualCoverBox(
                            coverUri = card.coverUri,
                            fallbackColorArgb = card.fallbackColorArgb,
                            fallbackTitle = card.title,
                            cornerRadius = if (isArtist) 60.dp else 6.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = card.title,
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                repeat(3 - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Native YouTube Music Explore screen (`YtmExploreScreen`):
 * - 3 quick tiles on top (`Новинки`, `Чарты`, `Настроения и жанры`)
 * - New Releases & Explore shelves
 * - 3-row horizontal scrolling grid of colored mood/genre tiles
 * - Charts track list
 * - 16:9 Music Videos & Live performances
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtmExploreScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by DualHomeRepository.exploreState.collectAsState()
    val account by AccountRepository.status.collectAsState()
    val listState = rememberLazyListState()
    var refreshing by remember { mutableStateOf(false) }
    var showYtmLogin by remember { mutableStateOf(false) }
    var activeMood by remember { mutableStateOf<MoodItem?>(null) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }

    LaunchedEffect(account.ytmConnected) {
        if (account.ytmConnected) DualHomeRepository.loadExplore()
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
    activeMood?.let { mood ->
        YtmMoodDetailSheet(
            mood = mood,
            navController = navController,
            onDismiss = { activeMood = null },
        )
    }

    val ytReleases = remember(state.newReleases) {
        state.newReleases.filter { it.service == ServiceSource.YTM }
    }
    val extraSections = remember(state.ytmExploreSections) {
        state.ytmExploreSections.filter { sec ->
            (sec.cards.isNotEmpty() || sec.videos.isNotEmpty()) &&
                !sec.title.contains("chart", ignoreCase = true) &&
                !sec.title.contains("чарт", ignoreCase = true) &&
                !sec.title.contains("new album", ignoreCase = true) &&
                !sec.title.contains("новые альбом", ignoreCase = true) &&
                !sec.title.contains("новинк", ignoreCase = true)
        }
    }

    // Compute section scroll target indices for the 3 top quick tiles.
    var idxCounter = 2 // header (0) + top-tiles (1)
    val releasesScrollIndex = if (ytReleases.isNotEmpty()) idxCounter.also { idxCounter += 2 } else idxCounter
    val moodsScrollIndex = idxCounter
    idxCounter += 2 // moods-hdr + moods-grid
    val chartsScrollIndex = if (state.ytmCharts.isNotEmpty()) idxCounter else moodsScrollIndex

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            scope.launch {
                refreshing = true
                DualHomeRepository.loadExplore(force = true)
                refreshing = false
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.YtmBackground),
    ) {
        LazyColumn(
            state = listState,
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
                item(key = "ytm-explore-login") { YtmNativeConnectCard { showYtmLogin = true } }
                return@LazyColumn
            }

            item(key = "top-quick-tiles") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .padding(bottom = 14.dp),
                ) {
                    YtmExploreQuickTile(
                        icon = Icons.Default.Album,
                        label = "Новинки",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            scope.launch { listState.animateScrollToItem(releasesScrollIndex) }
                        },
                    )
                    YtmExploreQuickTile(
                        icon = Icons.AutoMirrored.Filled.TrendingUp,
                        label = "Чарты",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            scope.launch { listState.animateScrollToItem(chartsScrollIndex) }
                        },
                    )
                    YtmExploreQuickTile(
                        icon = Icons.Default.Mood,
                        label = "Настроения и жанры",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            scope.launch { listState.animateScrollToItem(moodsScrollIndex) }
                        },
                    )
                }
            }

            if (ytReleases.isNotEmpty()) {
                item(key = "releases-hdr") {
                    Text(
                        text = "Новые альбомы и синглы",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
                    )
                }
                item(key = "releases-row") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(ytReleases, key = { it.uri }) { card ->
                            ShelfCardTile(card = card, style = ShelfStyle.YTM_NATIVE) {
                                YtmPlayback.openRecCard(navController, card)
                            }
                        }
                    }
                }
            }

            item(key = "moods-hdr") {
                Text(
                    text = "Настроения и жанры",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                )
            }
            item(key = "moods-grid") {
                LazyHorizontalGrid(
                    rows = GridCells.Fixed(3),
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(166.dp),
                ) {
                    items(state.moods, key = { "${it.title}:${it.params.orEmpty()}" }) { mood ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .width(168.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF1D1D1D))
                                .clickable { activeMood = mood },
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(5.dp)
                                    .fillMaxHeight()
                                    .background(Color(mood.colorArgb)),
                            )
                            Text(
                                text = mood.title,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                        }
                    }
                }
            }

            if (state.ytmCharts.isNotEmpty()) {
                item(key = "charts-hdr") {
                    Text(
                        text = "Чарты YouTube Music",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 10.dp),
                    )
                }
                items(state.ytmCharts.take(10), key = { it.track.uri }) { row ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                YtmPlayback.playDualTrack(row.track, state.ytmCharts.map { it.track }, "Чарты YT Music")
                            }
                            .padding(horizontal = 20.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = row.rank.toString(),
                            color = if (row.rank == 1) OrpheusColors.YtmAccent else Color(0xFFAAAAAA),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(22.dp),
                        )
                        DualCoverBox(
                            coverUri = row.track.coverUri,
                            fallbackColorArgb = 0xFF212121L,
                            fallbackTitle = row.track.title,
                            cornerRadius = 4.dp,
                            modifier = Modifier.size(44.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = row.track.title,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = row.track.artist,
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
                                .clickable { menuSong = DualCatalogService.toSongsModel(row.track) }
                                .padding(4.dp),
                        )
                    }
                }
            }

            if (state.videosAndLives.isNotEmpty()) {
                item(key = "videos-hdr") {
                    Text(
                        text = "Клипы и лайвы",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp),
                    )
                }
                item(key = "videos-row") {
                    VideosShelf16x9(
                        videos = state.videosAndLives.take(12),
                        showCornerBadge = false,
                        cornerRadius = 8.dp,
                        onClick = { YtmPlayback.playVideo(it) },
                    )
                }
            }

            if (extraSections.isNotEmpty()) {
                items(extraSections, key = { "exp-${it.id}" }) { section ->
                    ShelfSection(
                        section = section,
                        style = ShelfStyle.YTM_NATIVE,
                        onCardClick = { YtmPlayback.openRecCard(navController, it) },
                        onTrackClick = { t ->
                            YtmPlayback.playDualTrack(t, section.tracks, contextName = section.title)
                        },
                        onTrackMenu = { t -> menuSong = DualCatalogService.toSongsModel(t) },
                        onVideoClick = { YtmPlayback.playVideo(it) },
                    )
                }
            }
        }
    }
}

@Composable
private fun YtmExploreQuickTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .height(78.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF181818))
            .border(1.dp, Color(0xFF282828), RoundedCornerShape(10.dp))
            .pressable(0.96f, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            lineHeight = 14.sp,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun YtmMoodDetailSheet(
    mood: MoodItem,
    navController: NavController,
    onDismiss: () -> Unit,
) {
    var loading by remember(mood) { mutableStateOf(true) }
    var cards by remember(mood) { mutableStateOf<List<DualRecCard>>(emptyList()) }

    LaunchedEffect(mood) {
        loading = true
        cards = withContext(Dispatchers.IO) {
            val fromBrowse = if (!mood.browseId.isNullOrBlank()) {
                runCatching {
                    val page = YtmSessionManager.library.browseSection(mood.browseId, mood.params)
                    YtmNativeLogic.flattenMoodCards(page.shelves)
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            if (fromBrowse.isNotEmpty()) {
                fromBrowse
            } else {
                runCatching {
                    YtmSessionManager.metadata.playlists(mood.title, 0, 18).items.mapIndexed { idx, pl ->
                        com.music.spotui.data.repository.DualHomeMerge.ytmPlaylistToDual(
                            pl,
                            if (idx % 2 == 0) 0xFF281822L else 0xFF1E1F30L,
                        )
                    }.distinctBy { it.uri.ifBlank { it.id } }
                }.getOrDefault(emptyList())
            }
        }
        loading = false
    }

    LookSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141414),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color(mood.colorArgb)),
                )
                Text(
                    text = mood.title,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(10.dp))
            when {
                loading -> Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                ) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                }
                cards.isEmpty() -> Text(
                    text = "Подборки для этого настроения пока не найдены",
                    color = Color(0xFFAAAAAA),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
                )
                else -> LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(bottom = 8.dp),
                ) {
                    items(cards, key = { it.uri.ifBlank { it.id } }) { card ->
                        ShelfCardTile(card = card, style = ShelfStyle.YTM_NATIVE) {
                            onDismiss()
                            YtmPlayback.openRecCard(navController, card)
                        }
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

internal data class YtmLikedSongsMerge(
    val tracks: List<app.myspoti.api.Track>,
    val nextOffset: Int?,
)

/**
 * Appends a page of liked YTM songs without duplicating by track uri, and only advances
 * [YtmLikedSongsMerge.nextOffset] when the page made progress so an empty tail cannot loop.
 */
internal fun appendYtmLikedSongsPage(
    existing: List<app.myspoti.api.Track>,
    page: app.myspoti.api.Page<app.myspoti.api.Track>,
): YtmLikedSongsMerge {
    val seen = existing.mapTo(HashSet(existing.size)) { it.uri }
    val merged = existing + page.items.filter { seen.add(it.uri) }
    val next = page.nextOffset?.takeIf { it > 0 && it > page.offset && page.items.isNotEmpty() }
    return YtmLikedSongsMerge(merged, next)
}

/**
 * Native YouTube Music Library screen:
 * - Filter chips (`Плейлисты`, `Песни`, `Альбомы`, `Исполнители`, `Скачанные`)
 * - Sort selector (`По умолчанию`, `А–Я`, `Я–А`, `Сначала скачанные`)
 * - Pinned «Понравившаяся музыка» auto-playlist on top
 * - Saved account collections from `YtmLibrary.librarySnapshot()`
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtmLibraryScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val account by AccountRepository.status.collectAsState()
    val homeState by DualHomeRepository.homeState.collectAsState()
    var filter by rememberSaveable { mutableStateOf(YtmLibraryFilter.PLAYLISTS) }
    var sort by rememberSaveable { mutableStateOf(YtmLibrarySort.DEFAULT) }
    var sortSheetOpen by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf(YtmLibrarySnapshot()) }
    var likedSongsNextOffset by remember { mutableStateOf<Int?>(null) }
    var likedSongsLoadFailed by remember { mutableStateOf(false) }
    var likedSongsRetryNonce by remember { mutableStateOf(0) }
    var showYtmLogin by remember { mutableStateOf(false) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    val listState = rememberLazyListState()

    suspend fun loadLibrary() {
        if (!account.ytmConnected) return
        likedSongsLoadFailed = false
        val loaded = withContext(Dispatchers.IO) {
            runCatching { YtmSessionManager.library.librarySnapshot(songsLimit = 100) }
                .getOrDefault(YtmLibrarySnapshot())
        }
        snapshot = loaded
        likedSongsNextOffset = loaded.songsNextOffset?.takeIf { it > 0 }
    }

    LaunchedEffect(account.ytmConnected, account.ytmUser) {
        if (account.ytmConnected) loadLibrary() else {
            snapshot = YtmLibrarySnapshot()
            likedSongsNextOffset = null
            likedSongsLoadFailed = false
        }
    }
    LaunchedEffect(Unit) {
        TabReselect.library.collect {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }

    if (showYtmLogin) {
        YtmSignInDialog(onDismiss = { showYtmLogin = false })
    }
    menuSong?.let { sel ->
        SongOptionsSheet(song = sel, navController = navController, context = context, onDismiss = { menuSong = null })
    }
    if (sortSheetOpen) {
        LookSheet(
            onDismissRequest = { sortSheetOpen = false },
            containerColor = Color(0xFF141414),
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 18.dp),
            ) {
                Text(
                    text = "Сортировка",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
                YtmLibrarySort.entries.forEach { option ->
                    val selected = sort == option
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                sort = option
                                sortSheetOpen = false
                            }
                            .padding(horizontal = 20.dp, vertical = 13.dp),
                    ) {
                        Text(
                            text = option.label,
                            color = if (selected) Color.White else Color(0xFFB3B3B3),
                            fontSize = 15.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = OrpheusColors.YtmAccent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    val downloadedYtmTracks by remember(sort) {
        derivedStateOf {
            val raw = OfflineStore.tracks.values.filter { isYtmKey(it.trackId) }.sortedByDescending { it.addedAt }
            when (sort) {
                YtmLibrarySort.TITLE_ASC -> raw.sortedBy { it.title.lowercase() }
                YtmLibrarySort.TITLE_DESC -> raw.sortedByDescending { it.title.lowercase() }
                YtmLibrarySort.DEFAULT, YtmLibrarySort.DOWNLOADED_FIRST -> raw
            }
        }
    }
    val sortedPlaylists by remember(snapshot.playlists, sort) {
        derivedStateOf {
            YtmNativeLogic.sortPlaylists(snapshot.playlists, sort) { pl ->
                val id = pl.uri.substringAfterLast(':').removePrefix("VL")
                OfflineCollections.summary("ytmusic:playlist:$id").isFullyDownloaded
            }
        }
    }
    val likedSongsModels by remember(snapshot.tracks, sort) {
        derivedStateOf {
            val raw = snapshot.tracks.map(YtmNativeLogic::trackToSongsModel)
            YtmNativeLogic.sortSongs(raw, sort) { s ->
                OfflineStore.isDownloaded(s)
            }
        }
    }
    val sortedAlbums by remember(snapshot, sort) {
        derivedStateOf {
            YtmNativeLogic.mergeAndSortAlbums(snapshot, sort) { al ->
                val albumId = al.uri.substringAfterLast(':')
                OfflineCollections.summary("ytmusic:album:$albumId").isFullyDownloaded
            }
        }
    }
    val sortedArtists = remember(snapshot, sort) {
        YtmNativeLogic.mergeAndSortArtists(snapshot, sort)
    }
    val dlCollections by remember(sort) {
        derivedStateOf {
            val raw = OfflineCollections.collections.values.filter { it.uri.startsWith("ytmusic:") }
            when (sort) {
                YtmLibrarySort.TITLE_ASC -> raw.sortedBy { it.name.lowercase() }
                YtmLibrarySort.TITLE_DESC -> raw.sortedByDescending { it.name.lowercase() }
                else -> raw
            }
        }
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            scope.launch {
                refreshing = true
                loadLibrary()
                refreshing = false
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.YtmBackground),
    ) {
        LazyColumn(
            state = listState,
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
                    modifier = Modifier.padding(bottom = 10.dp),
                ) {
                    items(YtmLibraryFilter.entries, key = { it.name }) { chip ->
                        val active = filter == chip
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) Color.White else Color(0xFF181818))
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
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
            item(key = "ytm-lib-sort-row") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { sortSheetOpen = true }
                            .padding(vertical = 4.dp, horizontal = 2.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.SwapVert,
                            contentDescription = "Сортировка",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = sort.label,
                            color = Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            if (!account.ytmConnected && filter != YtmLibraryFilter.DOWNLOADED) {
                item(key = "ytm-lib-login") { YtmNativeConnectCard { showYtmLogin = true } }
                return@LazyColumn
            }

            when (filter) {
                YtmLibraryFilter.PLAYLISTS -> {
                    item(key = "ytm-liked-row") {
                        val likedDownloaded = OfflineCollections.summary("ytmusic:collection:liked").isFullyDownloaded
                        val likedCount = homeState.ytmLikedCount ?: snapshot.tracks.size.takeIf { it > 0 }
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
                                Icon(
                                    imageVector = Icons.Default.Favorite,
                                    contentDescription = null,
                                    tint = OrpheusColors.YtmAccent,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PushPin,
                                        contentDescription = null,
                                        tint = Color(0xFFAAAAAA),
                                        modifier = Modifier.size(12.dp),
                                    )
                                    Text(
                                        text = "Понравившаяся музыка",
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = listOfNotNull(
                                        "Автоплейлист",
                                        likedCount?.let { "$it треков" },
                                    ).joinToString(" · "),
                                    color = Color(0xFFAAAAAA),
                                    fontSize = 12.sp,
                                )
                            }
                            if (likedDownloaded) {
                                Icon(
                                    imageVector = Icons.Default.ArrowDownward,
                                    contentDescription = null,
                                    tint = Color(0xFF4ADE80),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                    items(sortedPlaylists, key = { it.uri }) { pl ->
                        val id = pl.uri.substringAfterLast(':').removePrefix("VL")
                        val itemUri = "ytmusic:playlist:$id"
                        val isDl = OfflineCollections.summary(itemUri).isFullyDownloaded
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
                                fallbackTitle = pl.name,
                                cornerRadius = 6.dp,
                                modifier = Modifier.size(54.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pl.name,
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = listOfNotNull(
                                        pl.owner,
                                        pl.trackCount.takeIf { it > 0 }?.let { "$it треков" },
                                    ).joinToString(" · ").ifBlank { "Плейлист" },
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
                        item(key = "ytm-songs-empty") {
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
                            val vid = s.url.removePrefix("ytmusic:track:")
                            val isDl = OfflineStore.isDownloaded(s)
                            val liked = rememberSaved("ytmusic:track:$vid")
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { YtmPlayback.playYtmSongs(likedSongsModels, idx, "Понравившаяся музыка", "ytmusic:collection:liked") }
                                    .padding(start = 20.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
                            ) {
                                DualCoverBox(
                                    coverUri = s.coverUri,
                                    fallbackColorArgb = 0xFF1E1E1EL,
                                    fallbackTitle = s.title,
                                    cornerRadius = 4.dp,
                                    modifier = Modifier.size(48.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(s.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(s.singer, color = Color(0xFFAAAAAA), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (isDl) {
                                    Icon(Icons.Default.ArrowDownward, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(15.dp))
                                }
                                DoubleLikeHeartButton(
                                    liked = liked,
                                    likedTint = OrpheusColors.YtmAccent,
                                    unlikedTint = Color(0xFF777777),
                                    hitSize = 34.dp,
                                    heartSize = 15.dp,
                                    requestProvider = {
                                        DoubleLikeRequest(
                                            service = ServiceSource.YTM,
                                            trackId = vid,
                                            title = s.title,
                                            artist = s.singer,
                                            album = s.album,
                                            durationMs = s.durationMs.toLong(),
                                            currentlyLiked = liked,
                                        )
                                    },
                                    onSingleTap = {
                                        DualCatalogService.toggleSingleLike(
                                            service = ServiceSource.YTM,
                                            id = vid,
                                            title = s.title,
                                            artist = s.singer,
                                            durationMs = s.durationMs.toLong(),
                                            liked = !liked,
                                        )
                                    },
                                )
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = null,
                                    tint = Color(0xFF888888),
                                    modifier = Modifier.size(28.dp).clickable { menuSong = s }.padding(4.dp),
                                )
                            }
                        }
                        if (likedSongsNextOffset != null) {
                            item(key = "ytm-songs-load-more") {
                                LaunchedEffect(likedSongsNextOffset, likedSongsModels.size, likedSongsRetryNonce) {
                                    val offset = likedSongsNextOffset ?: return@LaunchedEffect
                                    if (likedSongsLoadFailed) return@LaunchedEffect
                                    val page = withContext(Dispatchers.IO) {
                                        runCatching { YtmSessionManager.library.likedTracks(offset, 100) }.getOrNull()
                                    }
                                    if (page == null) {
                                        likedSongsLoadFailed = true
                                        return@LaunchedEffect
                                    }
                                    val merged = appendYtmLikedSongsPage(snapshot.tracks, page)
                                    snapshot = snapshot.copy(tracks = merged.tracks)
                                    likedSongsNextOffset = merged.nextOffset
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                                ) {
                                    if (likedSongsLoadFailed) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Text(
                                                text = "Не удалось загрузить треки",
                                                color = Color(0xFFAAAAAA),
                                                fontSize = 13.sp,
                                            )
                                            TextButton(
                                                onClick = {
                                                    likedSongsLoadFailed = false
                                                    likedSongsRetryNonce++
                                                },
                                            ) {
                                                Text(
                                                    text = "Повторить",
                                                    color = OrpheusColors.YtmAccent,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                    } else {
                                        CircularProgressIndicator(color = OrpheusColors.YtmAccent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                YtmLibraryFilter.ALBUMS -> {
                    if (sortedAlbums.isEmpty()) {
                        item(key = "ytm-albums-empty") {
                            Text(
                                text = "Сохранённые альбомы появятся здесь",
                                color = Color(0xFF888888),
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                            )
                        }
                    } else {
                        items(sortedAlbums, key = { it.uri }) { al ->
                            val albumId = al.uri.substringAfterLast(':')
                            val isDl = OfflineCollections.summary("ytmusic:album:$albumId").isFullyDownloaded
                            val artistLabel = al.artists.joinToString(", ") { it.name }.ifBlank { "YouTube Music" }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { navController.navigate(albumRoute(al.name, artistLabel, "ytmusic:album:$albumId")) }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                            ) {
                                DualCoverBox(
                                    coverUri = al.images.best(200)?.url.orEmpty(),
                                    fallbackColorArgb = 0xFF1E1E1EL,
                                    fallbackTitle = al.name,
                                    cornerRadius = 6.dp,
                                    modifier = Modifier.size(52.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(al.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("$artistLabel · Альбом", color = Color(0xFFAAAAAA), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (isDl) {
                                    Icon(Icons.Default.ArrowDownward, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                YtmLibraryFilter.ARTISTS -> {
                    if (sortedArtists.isEmpty()) {
                        item(key = "ytm-artists-empty") {
                            Text(
                                text = "Подписанные исполнители появятся здесь",
                                color = Color(0xFF888888),
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                            )
                        }
                    } else {
                        items(sortedArtists, key = { it.uri }) { ar ->
                            val artistId = if (ar.uri.startsWith("ytmusic:artist:")) ar.uri else "ytmusic:artist:${ar.uri.substringAfterLast(':')}"
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { navController.navigate(artistRoute(ar.name, artistId)) }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                            ) {
                                DualCoverBox(
                                    coverUri = ar.images.best(200)?.url.orEmpty(),
                                    fallbackColorArgb = 0xFF232323L,
                                    fallbackTitle = ar.name,
                                    cornerRadius = 26.dp,
                                    modifier = Modifier.size(52.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ar.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("YouTube Music · Исполнитель", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
                YtmLibraryFilter.DOWNLOADED -> {
                    items(dlCollections.size, key = { "dl-col:${dlCollections[it].uri}" }) { idx ->
                        val col = dlCollections[idx]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    when {
                                        col.uri == "ytmusic:collection:liked" -> navController.navigate(Routes.LikedYtm.route)
                                        col.uri.startsWith("ytmusic:album:") -> navController.navigate(albumRoute(col.name, "YouTube Music", col.uri))
                                        else -> navController.navigate(playlistRoute(col.uri, col.name))
                                    }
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
                    if (downloadedYtmTracks.isNotEmpty() && dlCollections.isNotEmpty()) {
                        item(key = "dl-sep") {
                            HorizontalDivider(
                                color = Color(0xFF222222),
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            )
                        }
                    }
                    if (downloadedYtmTracks.isEmpty() && dlCollections.isEmpty()) {
                        item(key = "dl-empty") {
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
                                DualCoverBox(coverUri = s.coverUri, fallbackColorArgb = 0xFF1E1E1EL, fallbackTitle = t.title, cornerRadius = 4.dp, modifier = Modifier.size(48.dp))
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
}

@Composable
internal fun YtmNativeConnectCard(onSignIn: () -> Unit) {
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
            YouTubeMusicBadge(modifier = Modifier.size(24.dp))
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
