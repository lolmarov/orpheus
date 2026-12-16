package com.music.spotui.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import app.myspoti.api.MediaKind
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.EntryContext
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.ListeningAnalytics
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.StatsPeriod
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
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.HubHomeMood
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.ShelfLayoutKind
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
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
import com.music.spotui.ui.components.spotifyImageUrl
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.allRecsRoute
import com.music.spotui.ui.navigation.categoryRoute
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusHubColors
import com.music.spotui.ui.theme.OrpheusHubRadii
import com.music.spotui.ui.theme.OrpheusHubSpacing
import com.music.spotui.ui.theme.OrpheusHubTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.random.Random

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
    var homeStatsEnabled by remember { mutableStateOf(isHomeStatsRowEnabled(context)) }
    var homeStatsSummary by remember { mutableStateOf<HomeStatsSummary?>(null) }
    val pinnedRefs by HubFeedPrefs.pinned.collectAsState()

    val pinnedSections = remember(pinnedRefs, state) {
        DualHomeRepository.pinnedSections(pinnedRefs, state)
    }

    val dailyTodayShelves = remember(state, pinnedRefs) {
        DualHomeRepository.dailyTodayShelves(pinnedRefs, state, maxRows = 10)
    }

    val listState = rememberLazyListState()
    var prevAccounts by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    suspend fun refreshHomeStats() {
        val enabled = isHomeStatsRowEnabled(context)
        homeStatsEnabled = enabled
        homeStatsSummary = if (enabled) {
            withContext(Dispatchers.IO) {
                computeHomeStatsSummary(
                    events = ListenHistory.allEvents(),
                    profileId = ListenHistory.currentProfileId(),
                )
            }
        } else {
            null
        }
    }
    var lastResume by remember { mutableStateOf<Long?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = lastResume
        lastResume = now
        if (previous == null || now - previous >= 15_000 || homeStatsEnabled != isHomeStatsRowEnabled(context)) {
            scope.launch { refreshHomeStats() }
        }
        if (previous != null && now - previous >= 60_000 && !DualHomeRepository.homeState.value.loading) {
            scope.launch { DualHomeRepository.loadHome() }
        }
    }
    LaunchedEffect(Unit) { ProfileCache.ensure(context) }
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
        if (changed) {
            homeStatsSummary = null
            refreshHomeStats()
        }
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

    fun openHomeCard(card: DualRecCard) {
        if (card.isMissingSpotifyMix()) {
            // A placeholder ID cannot be opened as a playlist or as the user's likes.
            if (refreshing) return
            refreshing = true
            scope.launch {
                try {
                    DualHomeRepository.loadHome(force = true)
                    if (DualHomeRepository.homeState.value.mainRecommendations.any { it.id == card.id }) {
                        Toast.makeText(context, "Подборка пока недоступна в Spotify", Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    refreshing = false
                }
            }
            return
        }
        if (card.kind == MediaKind.TRACK) SongPlayer.setEntryContext(EntryContext.HOME)
        YtmPlayback.openRecCard(navController, card)
    }
    fun playHomeTrack(track: DualTrackItem, section: DualRecSection) {
        SongPlayer.setEntryContext(EntryContext.HOME)
        YtmPlayback.playDualTrack(track, section.tracks, contextName = section.title)
    }
    fun playHomeVideo(clip: VideoClipItem) {
        SongPlayer.setEntryContext(EntryContext.HOME)
        YtmPlayback.playVideo(clip)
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
                    title = "Orpheus",
                    applyStatusBarsPadding = false,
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
                            onCardClick = ::openHomeCard,
                            onTrackClick = { track -> playHomeTrack(track, section) },
                            onTrackMenu = { track -> menuSong = DualCatalogService.toSongsModel(track) },
                            onVideoClick = ::playHomeVideo,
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
                        navController.navigate(Routes.AiDj.route) {
                            launchSingleTop = true
                        }
                    },
                    onHistory = {
                        navController.navigate(historyCardDestination(account))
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
                                onClick = { openHomeCard(card) },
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
                            onCardClick = ::openHomeCard,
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
                            onCardClick = ::openHomeCard,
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
                                    .heightIn(min = 36.dp)
                                    .clip(RoundedCornerShape(OrpheusHubRadii.Action))
                                    .background(OrpheusHubColors.SurfaceRaised)
                                    .clickable { showFeedEditor = true }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = "✎ Редактировать",
                                    color = OrpheusHubColors.TextPrimary,
                                    fontSize = 12.sp,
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
                            onCardClick = ::openHomeCard,
                            onTrackClick = { track -> playHomeTrack(track, section) },
                            onTrackMenu = { track -> menuSong = DualCatalogService.toSongsModel(track) },
                            onVideoClick = ::playHomeVideo,
                        )
                    }
                }
            }

            // Compact Home Stats row placed right after «Мои категории» (or last personal shelf).
            // Hidden completely when history is empty or SharedPreferences toggle is off.
            val visibleStats = if (homeStatsEnabled) homeStatsSummary else null
            if (visibleStats != null) {
                item(key = "home-stats-row") {
                    HubHomeStatsRow(
                        summary = visibleStats,
                        onClick = {
                            navController.navigate(Routes.Recap.route) {
                                launchSingleTop = true
                            }
                        },
                        modifier = Modifier.padding(top = 14.dp),
                    )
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
                        onCardClick = ::openHomeCard,
                        onTrackClick = { track -> playHomeTrack(track, section) },
                        onTrackMenu = { track -> menuSong = DualCatalogService.toSongsModel(track) },
                        onVideoClick = ::playHomeVideo,
                    )
                }
            }
        }
    }
}

internal const val HOME_STATS_PREFS_NAME = "orpheus_hub_stats"
internal const val HOME_STATS_SHOW_KEY = "show_home_stats"

internal data class HomeStatsSummary(
    val subtitle: String,
    val totalMinutes: Long,
    val dailyBarFractions: List<Float>,
    val dailyMinutes: List<Long> = emptyList(),
)

internal fun isHomeStatsRowEnabled(context: Context): Boolean = runCatching {
    context.getSharedPreferences(HOME_STATS_PREFS_NAME, Context.MODE_PRIVATE)
        .getBoolean(HOME_STATS_SHOW_KEY, true)
}.getOrDefault(true)

internal fun formatRussianDuration(minutes: Long): String {
    val safe = minutes.coerceAtLeast(0L)
    val h = safe / 60L
    val m = safe % 60L
    return when {
        h > 0L && m > 0L -> "$h ч $m мин"
        h > 0L -> "$h ч"
        else -> "$m мин"
    }
}

internal fun computeHomeStatsSummary(
    events: List<ListeningEvent>,
    today: LocalDate = LocalDate.now(),
    profileId: String? = null,
): HomeStatsSummary? {
    val scoped = if (profileId == null) events else events.filter { it.profileId == profileId }
    if (scoped.isEmpty()) return null
    val report = ListeningAnalytics.buildReport(events, StatsPeriod.Last7Days, today = today, profileId = profileId)
    val rawMins = if (report.bars.size == 7) {
        report.bars.map { it.minutes }
    } else {
        (0..6).map { offset ->
            val day = today.minusDays((6 - offset).toLong()).toString()
            report.dailyMinutes[day] ?: 0L
        }
    }
    val maxMin = rawMins.maxOrNull()?.coerceAtLeast(1L) ?: 1L
    val fractions = rawMins.map { mins ->
        if (mins <= 0L) 0f else (mins.toFloat() / maxMin.toFloat()).coerceIn(0.18f, 1f)
    }
    return HomeStatsSummary(
        subtitle = "${formatRussianDuration(report.totalMinutes)} за 7 дней",
        totalMinutes = report.totalMinutes,
        dailyBarFractions = fractions,
        dailyMinutes = rawMins,
    )
}

internal fun likedMixSubtitle(spotifyConnected: Boolean, ytmConnected: Boolean): String = when {
    spotifyConnected && ytmConnected -> "Spotify + YouTube Music"
    spotifyConnected -> "Spotify"
    ytmConnected -> "YouTube Music"
    else -> "Spotify + YouTube Music"
}

/**
 * Selects a deterministic, session-stable pair of two distinct album cover URIs for Mix B from
 * the cached liked songs of the services that are enabled.
 *
 * Recommendations, shelves and history are deliberately not sources: the card must show what the
 * combined liked mix is actually made of. [spotifyLikedCovers] and [ytmLikedCovers] are injected
 * by the caller (and by previews/tests) from the cache-backed pools; no network is involved.
 *
 * Returns an empty list when fewer than two distinct covers exist, which keeps the existing
 * shuffle-icon fallback. Playback is untouched: only the decoration of the launch card changes.
 */
internal fun selectSessionMixCovers(
    state: DualHomeState,
    sessionSeed: Long,
    spotifyLikedCovers: List<String> = emptyList(),
    ytmLikedCovers: List<String> = emptyList(),
): List<String> = selectSessionMixCovers(
    spotifyConnected = state.spotifyConnected,
    ytmConnected = state.ytmConnected,
    sessionSeed = sessionSeed,
    spotifyLikedCovers = spotifyLikedCovers,
    ytmLikedCovers = ytmLikedCovers,
)

internal fun selectSessionMixCovers(
    spotifyConnected: Boolean,
    ytmConnected: Boolean,
    sessionSeed: Long,
    spotifyLikedCovers: List<String> = emptyList(),
    ytmLikedCovers: List<String> = emptyList(),
): List<String> {
    fun cleanPool(covers: List<String>): List<String> =
        covers.map { it.trim() }.filter { it.isNotBlank() }.distinct()

    val spList = if (spotifyConnected) cleanPool(spotifyLikedCovers) else emptyList()
    val ytList = if (ytmConnected) cleanPool(ytmLikedCovers) else emptyList()
    val rng = Random(sessionSeed)

    if (spList.isNotEmpty() && ytList.isNotEmpty()) {
        val first = spList[rng.nextInt(spList.size)]
        val ytChoices = ytList.filter { it != first }
        if (ytChoices.isNotEmpty()) {
            return listOf(first, ytChoices[rng.nextInt(ytChoices.size)])
        }
    }

    val combined = (spList + ytList).distinct()
    if (combined.size < 2) return emptyList()
    val shuffled = combined.shuffled(rng)
    return listOf(shuffled[0], shuffled[1])
}

/**
 * Reads the already-cached liked covers for the enabled services only: Spotify's in-memory
 * [Api.LikedCache], and YouTube Music's downloaded liked-songs page cache. Nothing is fetched and
 * nothing is downloaded while the home screen renders; the disk read happens off the main thread.
 */
@Composable
internal fun rememberLikedMixCovers(
    spotifyConnected: Boolean,
    ytmConnected: Boolean,
    sessionSeed: Long,
): List<String> {
    val spotifyCache = Api.LikedCache.tracks
    val spotifyCovers = if (spotifyConnected) {
        remember(spotifyCache) {
            spotifyCache.orEmpty()
                .map { it.coverUri.trim() }
                .filter { it.isNotBlank() }
        }
    } else {
        emptyList()
    }

    val ytmCollection = OfflineCollections.collections["ytmusic:collection:liked"]
    val ytmCovers by produceState(
        initialValue = emptyList<String>(),
        key1 = ytmConnected,
        key2 = ytmCollection?.trackIds?.size ?: 0,
    ) {
        value = if (!ytmConnected) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    OfflineCollections.offlinePage("ytmusic:collection:liked")
                        ?.tracks
                        ?.map { it.coverUri.trim() }
                        ?.filter { it.isNotBlank() }
                        .orEmpty()
                }.getOrDefault(emptyList())
            }
        }
    }

    return remember(sessionSeed, spotifyConnected, ytmConnected, spotifyCovers, ytmCovers) {
        selectSessionMixCovers(
            spotifyConnected = spotifyConnected,
            ytmConnected = ytmConnected,
            sessionSeed = sessionSeed,
            spotifyLikedCovers = spotifyCovers,
            ytmLikedCovers = ytmCovers,
        )
    }
}

@Composable
internal fun HubHomeStatsRow(
    summary: HomeStatsSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = OrpheusHubSpacing.HorizontalPadding),
    ) {
        HorizontalDivider(thickness = 1.dp, color = OrpheusHubColors.Separator)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .testTag("hub_home_stats_row")
                .pressable(0.985f, onClick = onClick)
                .padding(vertical = 12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Моя неделя",
                    color = OrpheusHubColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = summary.subtitle,
                    color = OrpheusHubColors.TextSecondary,
                    style = OrpheusHubTypography.TabularMeta,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.height(28.dp),
            ) {
                summary.dailyBarFractions.take(7).forEachIndexed { index, frac ->
                    val minutes = summary.dailyMinutes.getOrNull(index)
                    val isEmpty = minutes != null && minutes <= 0L
                    if (isEmpty) {
                        // Neutral mark: a day without listening must not look like playback.
                        Box(
                            modifier = Modifier
                                .width(5.dp)
                                .height(4.dp)
                                .testTag("hub_week_day_${index}_empty")
                                .clip(RoundedCornerShape(2.dp))
                                .background(OrpheusHubColors.TextMuted.copy(alpha = 0.45f)),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .width(5.dp)
                                .height((28f * frac.coerceIn(0.10f, 1f)).dp.coerceAtLeast(4.dp))
                                .testTag("hub_week_day_$index")
                                .clip(RoundedCornerShape(2.dp))
                                .background(OrpheusHubColors.StatsBarCoral),
                        )
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = "›",
                color = OrpheusHubColors.Coral,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        HorizontalDivider(thickness = 1.dp, color = OrpheusHubColors.Separator)
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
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
    mixCovers: List<String>? = null,
) {
    val sessionMixSeed = rememberSaveable { (System.currentTimeMillis() / 60_000L) xor 0x5A17L }
    val resolvedMixCovers = if (mixCovers != null) {
        mixCovers
    } else {
        rememberLikedMixCovers(spotifyConnected, ytmConnected, sessionMixSeed)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = OrpheusHubSpacing.HorizontalPadding),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f),
            ) {
                BentoLikedTile(
                    title = "Любимые",
                    subtitle = when {
                        !spotifyConnected -> "Подключить Spotify"
                        state.spotifyLikedCount != null -> "Spotify · ${state.spotifyLikedCount}"
                        else -> "Spotify"
                    },
                    bgColor = if (spotifyConnected) OrpheusHubColors.SpotifyLikedBg else OrpheusHubColors.Surface,
                    heartColor = OrpheusHubColors.SpotifyLikedAccent,
                    subtitleColor = if (spotifyConnected) OrpheusHubColors.SpotifyLikedAccent else OrpheusHubColors.TextSecondary,
                    downloaded = spotifyConnected && OfflineCollections.summary("spotify:collection:tracks").isFullyDownloaded,
                    onClick = onSpotifyLiked,
                )
                BentoLikedTile(
                    title = "Любимые",
                    subtitle = when {
                        !ytmConnected -> "Подключить YTM"
                        state.ytmLikedCount != null -> "YT Music · ${state.ytmLikedCount}"
                        else -> "YT Music"
                    },
                    bgColor = if (ytmConnected) OrpheusHubColors.YtmLikedBg else OrpheusHubColors.Surface,
                    heartColor = OrpheusHubColors.YtmLikedAccent,
                    subtitleColor = if (ytmConnected) OrpheusHubColors.YtmLikedAccent else OrpheusHubColors.TextSecondary,
                    downloaded = ytmConnected && OfflineCollections.summary("ytmusic:collection:liked").isFullyDownloaded,
                    onClick = onYtmLiked,
                )
            }

            // Editorial AI DJ Door Card (home.png): ambient coral waves, NO separate play button.
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 120.dp)
                    .testTag("hub_ai_dj_door_card")
                    .clip(RoundedCornerShape(OrpheusHubRadii.GenreTile))
                    .background(OrpheusHubColors.AiDjDoorBg)
                    .drawWithContent {
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    OrpheusHubColors.AiDjDoorGlow.copy(alpha = 0.55f),
                                    Color.Transparent,
                                ),
                                center = Offset(size.width * 0.92f, size.height * 0.70f),
                                radius = maxOf(size.width, size.height) * 0.95f,
                            ),
                        )
                        drawContent()
                    }
                    .pressable(0.97f, onClick = onAiDj),
            ) {
                AiDjAmbientWaves(
                    modifier = Modifier.matchParentSize(),
                )
                Column(
                    verticalArrangement = Arrangement.Bottom,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                ) {
                    Spacer(Modifier.height(34.dp))
                    Text(
                        text = "ИИ DJ",
                        color = OrpheusHubColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.3).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Волна и запросы",
                        color = OrpheusHubColors.AiDjDoorSubtitle,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OrpheusHubSpacing.MinTouchTarget)
                .pressable(0.985f, onClick = onHistory)
                .padding(horizontal = 4.dp, vertical = 6.dp),
        ) {
            Text(
                text = "История",
                color = OrpheusHubColors.TextPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f, fill = false),
            ) {
                val lastLabel = state.lastHistoryTrack?.let {
                    listOf(it.title, it.artist).filter { s -> s.isNotBlank() }.joinToString(" · ")
                } ?: "Недавние прослушивания"
                Text(
                    text = lastLabel,
                    color = OrpheusHubColors.TextSecondary,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = "›",
                    color = OrpheusHubColors.TextMuted,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (spotifyConnected || ytmConnected) {
            Spacer(Modifier.height(4.dp))
            LikedMixCard(
                title = "Микс любимых",
                subtitle = likedMixSubtitle(spotifyConnected, ytmConnected),
                covers = resolvedMixCovers,
                loading = combinedMixLoading,
                onClick = onCombinedLikedMix,
                testTag = "hub_mix_b_card",
            )
        }
    }
}

@Composable
private fun AiDjAmbientWaves(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val waveW = w * 0.78f
        val startX = w - waveW + 6.dp.toPx()
        val scaleX = waveW / 120f
        val scaleY = (h * 0.74f) / 90f
        val path = Path()
        for (j in 0 until 22) {
            val frac = j / 21f
            val alpha = (0.18f + 0.44f * frac).coerceAtMost(0.62f)
            val strokeColor = Color(
                red = (0.98f - 0.02f * frac).coerceIn(0f, 1f),
                green = (0.36f + 0.25f * frac).coerceIn(0f, 1f),
                blue = (0.60f - 0.14f * frac).coerceIn(0f, 1f),
                alpha = alpha,
            )
            path.reset()
            val y0 = (12f + j * 1.35f) * scaleY
            val cx1 = startX + 35f * scaleX
            val cy1 = (-14f + j * 0.7f) * scaleY
            val mx = startX + 51f * scaleX
            val my = (29f + j * 0.7f) * scaleY
            val ex = startX + 116f * scaleX
            val ey = 7f * scaleY
            val cx2 = 2f * mx - cx1
            val cy2 = 2f * my - cy1
            path.moveTo(startX + 2f * scaleX, y0)
            path.quadraticTo(cx1, cy1, mx, my)
            path.quadraticTo(cx2, cy2, ex, ey)
            drawPath(
                path = path,
                color = strokeColor,
                style = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        // Soft left mask so the ambient wave fades smoothly before the bottom-left title.
        drawRect(
            brush = Brush.horizontalGradient(
                0f to OrpheusHubColors.AiDjDoorBg,
                0.38f to OrpheusHubColors.AiDjDoorBg.copy(alpha = 0.85f),
                0.62f to Color.Transparent,
                startX = 0f,
                endX = w,
            ),
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun MixBLeadingArtwork(covers: List<String>) {
    if (covers.size >= 2) {
        val leftUrl = remember(covers[0]) { spotifyImageUrl(covers[0]) ?: covers[0] }
        val rightUrl = remember(covers[1]) { spotifyImageUrl(covers[1]) ?: covers[1] }
        Box(
            modifier = Modifier
                .width(47.dp)
                .height(34.dp),
        ) {
            Box(
                modifier = Modifier
                    .offset(x = 1.dp, y = 1.dp)
                    .size(32.dp)
                    .graphicsLayer { rotationZ = -8f }
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color(0xFF2B243B)),
            ) {
                GlideImage(
                    transition = CrossFade,
                    model = leftUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .offset(x = 14.dp, y = 1.dp)
                    .size(32.dp)
                    .graphicsLayer {
                        rotationZ = 8f
                        shadowElevation = 4.dp.toPx()
                        shape = RoundedCornerShape(5.dp)
                        clip = true
                    }
                    .background(Color(0xFF392835))
                    .border(0.75.dp, Color(0xFF16131A), RoundedCornerShape(5.dp)),
            ) {
                GlideImage(
                    transition = CrossFade,
                    model = rightUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    } else {
        // Fallback shuffle glyph when fewer than 2 covers are available (non-clickable decorative).
        Canvas(
            modifier = Modifier
                .width(42.dp)
                .height(34.dp),
        ) {
            val sx = size.width / 40f
            val sy = size.height / 36f
            val sw = 2.6.dp.toPx()
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val peachPath = Path().apply {
                moveTo(3f * sx, 10f * sy)
                lineTo(7f * sx, 10f * sy)
                cubicTo(18f * sx, 10f * sy, 18f * sx, 26f * sy, 29f * sx, 26f * sy)
                lineTo(35f * sx, 26f * sy)
                moveTo(30f * sx, 21f * sy)
                lineTo(35f * sx, 26f * sy)
                lineTo(30f * sx, 31f * sy)
            }
            val coralPath = Path().apply {
                moveTo(3f * sx, 26f * sy)
                lineTo(7f * sx, 26f * sy)
                cubicTo(18f * sx, 26f * sy, 18f * sx, 10f * sy, 29f * sx, 10f * sy)
                lineTo(35f * sx, 10f * sy)
                moveTo(30f * sx, 5f * sy)
                lineTo(35f * sx, 10f * sy)
                lineTo(30f * sx, 15f * sy)
            }
            drawPath(peachPath, color = OrpheusHubColors.Peach, style = stroke)
            drawPath(coralPath, color = OrpheusHubColors.Coral, style = stroke)
        }
    }
}

@Composable
private fun PlainMixPlayTriangle(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sx = size.width / 30f
        val sy = size.height / 32f
        val p = Path().apply {
            moveTo(9f * sx, 7f * sy)
            quadraticTo(9f * sx, 5f * sy, 11f * sx, 6f * sy)
            lineTo(25f * sx, 15f * sy)
            quadraticTo(26.5f * sx, 16f * sy, 25f * sx, 17f * sy)
            lineTo(11f * sx, 26f * sy)
            quadraticTo(9f * sx, 27f * sy, 9f * sx, 25f * sy)
            close()
        }
        drawPath(path = p, color = tint)
    }
}

/**
 * One card for the combined liked mix ("Микс любимых"), shared by Hub Home (Mix B) and the
 * Library. Launch behaviour, both services and the cached-cover artwork stay with the caller.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun LikedMixCard(
    title: String,
    subtitle: String,
    covers: List<String>,
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clip(RoundedCornerShape(OrpheusHubRadii.Action))
            .background(OrpheusHubColors.SurfaceRaised)
            .pressable(0.985f, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 10.dp),
    ) {
        MixBLeadingArtwork(covers = covers)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = OrpheusHubColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = OrpheusHubColors.MixSubtitle,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (loading) {
            CircularProgressIndicator(
                color = OrpheusHubColors.Coral,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
            )
        } else {
            PlainMixPlayTriangle(
                tint = OrpheusHubColors.MixPlayTriangle,
                modifier = Modifier.size(24.dp),
            )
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
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(OrpheusHubRadii.GenreTile))
            .background(bgColor)
            .pressable(0.97f, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp),
    ) {
        HeartGlyph(color = heartColor)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = OrpheusHubColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = subtitleColor,
                style = OrpheusHubTypography.TabularMeta.copy(fontSize = 11.5.sp),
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
internal fun SectionHeaderRow(
    title: String,
    actionLabel: String?,
    onAction: () -> Unit,
    actionColor: Color = OrpheusHubColors.Coral,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = OrpheusHubSpacing.HorizontalPadding, end = OrpheusHubSpacing.HorizontalPadding, top = 20.dp, bottom = 10.dp),
    ) {
        Text(
            text = title,
            color = OrpheusHubColors.TextPrimary,
            style = OrpheusHubTypography.SectionTitle,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (!actionLabel.isNullOrBlank()) {
            Box(
                contentAlignment = Alignment.CenterEnd,
                modifier = Modifier
                    .heightIn(min = OrpheusHubSpacing.MinTouchTarget)
                    .clickable(onClick = onAction)
                    .padding(start = 12.dp),
            ) {
                Text(
                    text = actionLabel,
                    color = actionColor,
                    style = OrpheusHubTypography.TabularMeta.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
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

internal fun DualRecCard.isMissingSpotifyMix() =
    service == ServiceSource.SPOTIFY && (id == "sp-discover-fallback" || id == "sp-release-fallback")

// Only for missing artwork. Never put a title or a service badge over real Spotify artwork.
@Composable
private fun SpotifyMixArtwork(radar: Boolean, modifier: Modifier) {
    Canvas(modifier.clip(RoundedCornerShape(OrpheusHubRadii.Cover))) {
        val w = size.width
        if (radar) {
            drawRect(Brush.linearGradient(listOf(Color(0xFF241637), Color(0xFFB34366))))
            val pivot = Offset(.42f * w, .58f * w)
            repeat(10) { i ->
                drawCircle(Color(0xFFFFBD95), (.06f + .076f * i) * w, pivot, style = Stroke(w * .009f))
            }
            drawLine(Color(0xFFFFDFBC), pivot, Offset(w, .12f * w), .017f * w)
            drawCircle(Color(0xFFFFDFBC), .06f * w, pivot)
        } else {
            drawRect(Brush.verticalGradient(listOf(Color(0xFF133243), Color(0xFF167266))))
            drawCircle(Color(0xFFFFD49D), .14f * w, Offset(.69f * w, .31f * w))
            repeat(11) { i ->
                val y = (.40f + i * .048f) * w
                val wave = Path().apply {
                    moveTo(0f, y)
                    cubicTo(w * .43f, y + w * .53f, w * .63f, y - w * .16f, w, y + w * .09f)
                }
                drawPath(wave, Color(0xFFA8F7D8), style = Stroke(w * .012f))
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
        val square = Modifier.fillMaxWidth().aspectRatio(1f)
        if (card.service == ServiceSource.SPOTIFY && card.coverUri.isBlank() && showSubtitleServiceIcon) {
            SpotifyMixArtwork(radar = card.id == "sp-release-fallback" || card.subtitle.contains("пятница"), modifier = square)
        } else DualCoverBox(
            coverUri = card.coverUri,
            fallbackColorArgb = card.fallbackColorArgb,
            fallbackTitle = card.title,
            cornerRadius = OrpheusHubRadii.Cover,
            modifier = square,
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
            card.isMissingSpotifyMix() -> "Spotify · Обновить"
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
