package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.preferences.HubFeedPrefs
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.CrossServiceFeatures
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualHomeState
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.HubHomeMood
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.ShelfLayoutKind
import com.music.spotui.di.Haptics
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.AiDjLaunchHost
import com.music.spotui.ui.components.AiWaveformGlyph
import com.music.spotui.ui.components.DownloadBadge
import com.music.spotui.ui.components.DualCoverBox
import com.music.spotui.ui.components.HeartGlyph
import com.music.spotui.ui.components.OrpheusHeader
import com.music.spotui.ui.components.ServiceCornerBadge
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.ShelfHeaderActionText
import com.music.spotui.ui.components.ShelfSection
import com.music.spotui.ui.components.ShelfStyle
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.allRecsRoute
import com.music.spotui.ui.navigation.categoryRoute
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusLyreMark
import kotlinx.coroutines.launch

/**
 * Screen 01: Orpheus Hub Home.
 * Features clean header (logo + avatar -> Settings), asymmetric Bento ("Любимые Spotify",
 * "Любимые YT Music", "ИИ DJ", "История"), 2x2 Main Recommendations, horizontal Spotify & YTM
 * shelves with working "Все ›", and "Недавно слушал".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HubHomeScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by DualHomeRepository.homeState.collectAsState()
    val account by AccountRepository.status.collectAsState()
    var refreshing by remember { mutableStateOf(false) }
    var showAiSheet by remember { mutableStateOf(false) }
    var aiInitialPrompt by remember { mutableStateOf("") }
    var showYtmLogin by remember { mutableStateOf(false) }
    var showFeedEditor by remember { mutableStateOf(false) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    var combinedMixLoading by remember { mutableStateOf(false) }
    val pinnedRefs by HubFeedPrefs.pinned.collectAsState()

    val pinnedSections = remember(pinnedRefs, state) {
        DualHomeRepository.pinnedSections(pinnedRefs, state)
    }

    val dailyTodayShelves = remember(state, pinnedRefs) {
        DualHomeRepository.dailyTodayShelves(pinnedRefs, state, maxRows = 10)
    }

    val listState = rememberLazyListState()
    var prevAccounts by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (prevAccounts != null && !DualHomeRepository.homeState.value.loading) {
            scope.launch { DualHomeRepository.loadHome() }
        }
    }
    LaunchedEffect(Unit) {
        ProfileCache.ensure(context)
    }
    LaunchedEffect(Unit) {
        TabReselect.home.collect {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }
    val spotifyReady by app.myspoti.host.android.MyspotiRuntime.api.ready.collectAsState()
    LaunchedEffect(account.spotifyConnected, account.ytmConnected) {
        val cur = account.spotifyConnected to account.ytmConnected
        val changed = prevAccounts != null && prevAccounts != cur
        prevAccounts = cur
        DualHomeRepository.loadHome(force = changed)
    }
    LaunchedEffect(spotifyReady, account.spotifyConnected, state.loading) {
        if (spotifyReady && account.spotifyConnected && !state.loading && state.spotifySections.isEmpty()) {
            DualHomeRepository.loadHome(force = true)
        }
    }

    AiDjLaunchHost(
        open = showAiSheet,
        navController = navController,
        initialPrompt = aiInitialPrompt,
        onDismiss = {
            showAiSheet = false
            aiInitialPrompt = ""
        },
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
    if (showFeedEditor) {
        HubFeedEditorDialog(
            navController = navController,
            homeState = state,
            spotifyConnected = account.spotifyConnected,
            ytmConnected = account.ytmConnected,
            onDismiss = { showFeedEditor = false },
        )
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            scope.launch {
                refreshing = true
                try {
                    if (state.hubActiveMood == HubHomeMood.ALL) {
                        DualHomeRepository.loadHome(force = true)
                    } else {
                        DualHomeRepository.selectHubMood(state.hubActiveMood, force = true)
                    }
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
                    title = "Orpheus",
                    showLyreLogo = true,
                    avatarUrl = ProfileCache.imageUrl,
                    initial = initial,
                    onAvatarClick = { navController.navigate(Routes.Settings.route) },
                )
            }

            item(key = "mood-chips") {
                HubHomeMoodChipsRow(
                    selected = state.hubActiveMood,
                    onSelect = { mood ->
                        Haptics.click()
                        scope.launch { DualHomeRepository.selectHubMood(mood) }
                    },
                )
            }

            if (state.hubActiveMood != HubHomeMood.ALL) {
                val activeMood = state.hubActiveMood
                item(key = "mood-flow-banner") {
                    HubMoodFlowBanner(
                        mood = activeMood,
                        onAiDj = {
                            aiInitialPrompt = activeMood.aiPrompt
                            showAiSheet = true
                        },
                        onOpenCatalog = {
                            navController.navigate(categoryRoute(activeMood.label, activeMood.label))
                        },
                    )
                }
                if (state.hubMoodLoading && state.hubMoodShelves.isEmpty()) {
                    item(key = "mood-loading") {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                        ) {
                            CircularProgressIndicator(
                                color = OrpheusColors.AccentCoral,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                } else if (state.hubMoodShelves.isEmpty()) {
                    item(key = "mood-empty") {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 32.dp),
                        ) {
                            Text(
                                text = "Для настроения «${activeMood.label}» пока не нашлось полок",
                                color = OrpheusColors.TextSecondary,
                                fontSize = 13.5.sp,
                            )
                            Text(
                                text = "Соберите персональный поток с ИИ DJ или вернитесь ко «Всё»",
                                color = OrpheusColors.TextMuted,
                                fontSize = 12.sp,
                            )
                        }
                    }
                } else {
                    items(state.hubMoodShelves, key = { "mood-${activeMood.id}-${it.service}-${it.id}" }) { section ->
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
                }
                return@LazyColumn
            }

            item(key = "bento") {
                HubBentoBlock(
                    state = state,
                    spotifyConnected = account.spotifyConnected,
                    ytmConnected = account.ytmConnected,
                    onSpotifyLiked = {
                        if (account.spotifyConnected) navController.navigate(Routes.Liked.route)
                        else navController.navigate(Routes.Settings.route)
                    },
                    onYtmLiked = {
                        if (account.ytmConnected) navController.navigate(Routes.LikedYtm.route)
                        else showYtmLogin = true
                    },
                    onAiDj = {
                        aiInitialPrompt = ""
                        showAiSheet = true
                    },
                    onHistory = {
                        val last = state.lastHistoryTrack
                        if (account.spotifyConnected) navController.navigate(Routes.Recent.route)
                        else if (last != null) YtmPlayback.playDualTrack(last)
                        else showYtmLogin = !account.ytmConnected
                    },
                    combinedMixLoading = combinedMixLoading,
                    onCombinedLikedMix = {
                        if (!combinedMixLoading) {
                            combinedMixLoading = true
                            scope.launch {
                                val res = try {
                                    CrossServiceFeatures.startCombinedLikedMix(context)
                                } finally {
                                    combinedMixLoading = false
                                }
                                res.onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Нет треков для микса", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                )
            }

            if (state.mainRecommendations.isNotEmpty()) {
                item(key = "main-recs-header") {
                    SectionHeaderRow(title = "Главные рекомендации", actionLabel = null, onAction = {})
                }
                val rows = state.mainRecommendations.chunked(2)
                items(rows.size, key = { "main-row-$it" }) { idx ->
                    val rowCards = rows[idx]
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        rowCards.forEach { card ->
                            HubRecCardTile(
                                card = card,
                                modifier = Modifier.weight(1f),
                                showServiceBadge = false,
                                showSubtitleServiceIcon = true,
                                onClick = { YtmPlayback.openRecCard(navController, card) },
                            )
                        }
                        if (rowCards.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }

            if (account.spotifyConnected) {
                if (state.spotifyShelf.isNotEmpty()) {
                    item(key = "sp-shelf") {
                        val spShelfSection = remember(state.spotifyShelf) {
                            DualRecSection(
                                id = "hub-sp-shelf",
                                title = "Ещё от Spotify",
                                service = ServiceSource.SPOTIFY,
                                cards = state.spotifyShelf.take(10),
                                layoutKind = ShelfLayoutKind.CARDS,
                            )
                        }
                        ShelfSection(
                            section = spShelfSection,
                            style = ShelfStyle.HUB,
                            headerAction = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ServiceInlineIcon(service = ServiceSource.SPOTIFY, size = 14.dp)
                                    ShelfHeaderActionText(
                                        label = "Все ›",
                                        onClick = { navController.navigate(allRecsRoute("spotify")) },
                                    )
                                }
                            },
                            onCardClick = { YtmPlayback.openRecCard(navController, it) },
                        )
                    }
                }
            } else {
                item(key = "sp-connect-prompt") {
                    ConnectSecondServiceCard(
                        service = ServiceSource.SPOTIFY,
                        title = "Подключить Spotify",
                        subtitle = "Любимые треки, Открытия недели и Новинки",
                        onClick = { navController.navigate(Routes.Settings.route) },
                    )
                }
            }

            if (account.ytmConnected) {
                if (state.ytmShelf.isNotEmpty()) {
                    item(key = "ytm-shelf") {
                        val ytmShelfSection = remember(state.ytmShelf) {
                            DualRecSection(
                                id = "hub-ytm-shelf",
                                title = "Ещё от YouTube Music",
                                service = ServiceSource.YTM,
                                cards = state.ytmShelf.take(10),
                                layoutKind = ShelfLayoutKind.CARDS,
                            )
                        }
                        ShelfSection(
                            section = ytmShelfSection,
                            style = ShelfStyle.HUB,
                            headerAction = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ServiceInlineIcon(service = ServiceSource.YTM, size = 14.dp)
                                    ShelfHeaderActionText(
                                        label = "Все ›",
                                        onClick = { navController.navigate(allRecsRoute("ytm")) },
                                    )
                                }
                            },
                            onCardClick = { YtmPlayback.openRecCard(navController, it) },
                        )
                    }
                }
            } else {
                item(key = "ytm-connect-prompt") {
                    ConnectSecondServiceCard(
                        service = ServiceSource.YTM,
                        title = "Подключить YouTube Music",
                        subtitle = "Супермикс, ремиксы, каверы и клипы 16:9",
                        onClick = { showYtmLogin = true },
                    )
                }
            }

            // Middle Tier: User-pinned categories + «✎ Редактировать»
            if (account.spotifyConnected || account.ytmConnected) {
                item(key = "my-cats-hdr") {
                    Column(Modifier.fillMaxWidth().padding(top = 22.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .height(1.dp)
                                .background(Color(0x14FFFFFF)),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
                        ) {
                            Text(
                                text = "Мои категории",
                                color = OrpheusColors.TextPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.2).sp,
                            )
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF161B2B))
                                    .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.42f), RoundedCornerShape(14.dp))
                                    .clickable { showFeedEditor = true }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = "✎ Редактировать",
                                    color = OrpheusColors.TextPrimary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                if (pinnedSections.isEmpty()) {
                    item(key = "my-cats-empty") {
                        Text(
                            text = "Нажми «Редактировать», чтобы закрепить нужные полки из Spotify или YouTube Music",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showFeedEditor = true }
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                        )
                    }
                } else {
                    items(pinnedSections, key = { "pin-${it.service}-${it.id}" }) { section ->
                        ShelfSection(
                            section = section,
                            style = ShelfStyle.HUB,
                            headerAction = {
                                ServiceInlineIcon(service = section.service, size = 15.dp)
                            },
                            onHeaderLongClick = {
                                Haptics.click()
                                showFeedEditor = true
                            },
                            onCardClick = { YtmPlayback.openRecCard(navController, it) },
                            onTrackClick = { track ->
                                YtmPlayback.playDualTrack(track, section.tracks, contextName = section.title)
                            },
                            onTrackMenu = { track -> menuSong = DualCatalogService.toSongsModel(track) },
                            onVideoClick = { YtmPlayback.playVideo(it) },
                        )
                    }
                }
            }

            // Bottom Tier: Multi-Row 2x-Daily Rotating «Сегодня» (меняется 2 раза в день)
            if (dailyTodayShelves.isNotEmpty()) {
                item(key = "today-hdr") {
                    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .height(1.dp)
                                .background(Color(0x14FFFFFF)),
                        )
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 2.dp),
                        ) {
                            Text(
                                text = "Сегодня",
                                color = OrpheusColors.TextPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.2).sp,
                            )
                            Text(
                                text = "категории меняются раз в 3 дня",
                                color = OrpheusColors.TextMuted,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(bottom = 1.dp),
                            )
                        }
                    }
                }

                items(dailyTodayShelves, key = { "today-${it.service}-${it.id}" }) { section ->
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
            }
        }
    }
}

@Composable
internal fun HubBentoBlock(
    state: DualHomeState,
    spotifyConnected: Boolean,
    ytmConnected: Boolean,
    onSpotifyLiked: () -> Unit,
    onYtmLiked: () -> Unit,
    onAiDj: () -> Unit,
    onHistory: () -> Unit,
    combinedMixLoading: Boolean = false,
    onCombinedLikedMix: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                BentoLikedTile(
                    title = "Любимые",
                    subtitle = when {
                        !spotifyConnected -> "Подключить Spotify"
                        state.spotifyLikedCount != null -> "Spotify · ${state.spotifyLikedCount}"
                        else -> "Spotify"
                    },
                    bgColor = if (spotifyConnected) Color(0xFF111B16) else OrpheusColors.Surface,
                    heartColor = OrpheusColors.SpotifyBrand,
                    subtitleColor = if (spotifyConnected) Color(0xFF4ADE80) else OrpheusColors.TextSecondary,
                    downloaded = spotifyConnected && OfflineCollections.isDownloaded("spotify:collection:tracks"),
                    onClick = onSpotifyLiked,
                )
                BentoLikedTile(
                    title = "Любимые",
                    subtitle = when {
                        !ytmConnected -> "Подключить YTM"
                        state.ytmLikedCount != null -> "YT Music · ${state.ytmLikedCount}"
                        else -> "YT Music"
                    },
                    bgColor = if (ytmConnected) Color(0xFF1D1318) else OrpheusColors.Surface,
                    heartColor = OrpheusColors.YouTubeMusicBrand,
                    subtitleColor = if (ytmConnected) Color(0xFFF06277) else OrpheusColors.TextSecondary,
                    downloaded = ytmConnected && OfflineCollections.isDownloaded("ytmusic:collection:liked"),
                    onClick = onYtmLiked,
                )
            }

            Column(
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .weight(1f)
                    .height(122.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(OrpheusColors.SurfaceElevated)
                    .pressable(0.97f, onClick = onAiDj)
                    .padding(14.dp),
            ) {
                Column {
                    AiWaveformGlyph(color = OrpheusColors.AccentCoral)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "ИИ DJ",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Запрос или поток",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.End)
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(OrpheusColors.AccentCoral),
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "ИИ DJ",
                        tint = Color(0xFF200913),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .pressable(0.985f, onClick = onHistory)
                .padding(horizontal = 4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                HistoryClockIcon()
                Text(
                    text = "История",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                val lastLabel = state.lastHistoryTrack?.let {
                    listOf(it.title, it.artist).filter { s -> s.isNotBlank() }.joinToString(" · ")
                } ?: "Недавние прослушивания"
                Text(
                    text = lastLabel,
                    color = OrpheusColors.TextSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "›",
                color = OrpheusColors.TextMuted,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (spotifyConnected || ytmConnected) {
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(OrpheusColors.SurfaceElevated)
                    .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                    .pressable(0.985f, onClick = onCombinedLikedMix)
                    .padding(horizontal = 14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    OrpheusLyreMark(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 34f,
                    )
                    Column {
                        Text(
                            text = "Общий микс любимых",
                            color = OrpheusColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Spotify + YT Music вперемешку",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (combinedMixLoading) {
                    CircularProgressIndicator(
                        color = OrpheusColors.AccentCoral,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(OrpheusColors.AccentCoral),
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Запустить общий микс любимых",
                            tint = Color(0xFF200913),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BentoLikedTile(
    title: String,
    subtitle: String,
    bgColor: Color,
    heartColor: Color,
    subtitleColor: Color,
    downloaded: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .pressable(0.97f, onClick = onClick)
            .padding(horizontal = 12.dp),
    ) {
        HeartGlyph(color = heartColor)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = subtitleColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (downloaded) {
            DownloadBadge(OfflineStatus.Done, size = 14.dp)
        }
    }
}

@Composable
private fun HistoryClockIcon() {
    Canvas(modifier = Modifier.size(15.dp)) {
        val c = Color(0xFFD98C5F)
        drawCircle(color = c, style = Stroke(width = 1.6.dp.toPx()))
        drawLine(
            color = c,
            start = Offset(size.width / 2f, size.height * 0.27f),
            end = Offset(size.width / 2f, size.height / 2f),
            strokeWidth = 1.6.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawLine(
            color = c,
            start = Offset(size.width / 2f, size.height / 2f),
            end = Offset(size.width * 0.68f, size.height * 0.62f),
            strokeWidth = 1.6.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun SectionHeaderRow(
    title: String,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
    ) {
        Text(
            text = title,
            color = OrpheusColors.TextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.2).sp,
        )
        if (!actionLabel.isNullOrBlank()) {
            Text(
                text = actionLabel,
                color = OrpheusColors.TextSecondary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clickable(onClick = onAction)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
internal fun HubHomeMoodChipsRow(
    selected: HubHomeMood,
    onSelect: (HubHomeMood) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp),
    ) {
        items(HubHomeMood.entries, key = { it.id }) { mood ->
            val active = mood == selected
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(if (active) OrpheusColors.AccentCoral else OrpheusColors.Surface)
                    .border(
                        width = 1.dp,
                        color = if (active) OrpheusColors.AccentCoral else Color(0x16FFFFFF),
                        shape = RoundedCornerShape(17.dp),
                    )
                    .pressable(0.96f) { onSelect(mood) }
                    .padding(horizontal = 14.dp),
            ) {
                Text(
                    text = mood.label,
                    color = if (active) Color(0xFF200913) else OrpheusColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun HubMoodFlowBanner(
    mood: HubHomeMood,
    onAiDj: () -> Unit,
    onOpenCatalog: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(OrpheusColors.SurfaceElevated)
            .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.32f), RoundedCornerShape(16.dp))
            .pressable(0.985f, onClick = onAiDj)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            AiWaveformGlyph(color = OrpheusColors.AccentCoral)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Поток «${mood.label}»",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Собрать микс с ИИ DJ или выбрать подборку ниже",
                    color = OrpheusColors.TextSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(OrpheusColors.Surface)
                    .clickable(onClick = onOpenCatalog)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "Каталог ›",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(OrpheusColors.AccentCoral),
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Запустить ИИ DJ",
                    tint = Color(0xFF200913),
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@Composable
internal fun HubRecCardTile(
    card: DualRecCard,
    modifier: Modifier = Modifier,
    showServiceBadge: Boolean = false,
    showSubtitleServiceIcon: Boolean = false,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier.pressable(0.97f, onClick = onClick),
    ) {
        DualCoverBox(
            coverUri = card.coverUri,
            fallbackColorArgb = card.fallbackColorArgb,
            fallbackTitle = card.title,
            cornerRadius = 14.dp,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            badge = if (showServiceBadge) {
                { ServiceCornerBadge(card.service) }
            } else {
                null
            },
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = card.title,
            color = OrpheusColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val serviceLabel = if (card.service == ServiceSource.SPOTIFY) "Spotify" else "YouTube Music"
        val subtitleText = when {
            card.subtitle.isBlank() || card.subtitle.trim().equals("Музыка для тебя", ignoreCase = true) -> serviceLabel
            showSubtitleServiceIcon &&
                !card.subtitle.contains("Spotify", ignoreCase = true) &&
                !card.subtitle.contains("YouTube", ignoreCase = true) &&
                !card.subtitle.contains("YT Music", ignoreCase = true) -> "$serviceLabel · ${card.subtitle}"
            else -> card.subtitle
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (showSubtitleServiceIcon) {
                ServiceInlineIcon(service = card.service, size = 11.dp)
            }
            Text(
                text = subtitleText,
                color = OrpheusColors.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

@Composable
private fun ConnectSecondServiceCard(
    service: ServiceSource,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val bg = if (service == ServiceSource.SPOTIFY) Color(0xFF111B16) else Color(0xFF1D1318)
    val accent = if (service == ServiceSource.SPOTIFY) OrpheusColors.SpotifyBrand else OrpheusColors.YouTubeMusicBrand
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
            .pressable(0.98f, onClick = onClick)
            .padding(14.dp),
    ) {
        com.music.spotui.ui.components.ServiceInlineIcon(service, size = 24.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = subtitle,
                color = OrpheusColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = "Войти ›",
            color = accent,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
