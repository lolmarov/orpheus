package com.music.spotui.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import com.music.spotui.data.repository.DualRecentItem
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.HubHomeMood
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.ShelfLayoutKind
import com.music.spotui.data.repository.SpotifyMixLoadState
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.AiDjLaunchHost
import com.music.spotui.ui.components.AiWaveformGlyph
import com.music.spotui.ui.components.DownloadBadge
import com.music.spotui.ui.components.HeartGlyph
import com.music.spotui.ui.components.OrpheusProfileAvatar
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
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.allRecsRoute
import com.music.spotui.ui.navigation.categoryRoute
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusHubColors
import com.music.spotui.ui.theme.OrpheusHubRadii
import com.music.spotui.ui.theme.OrpheusHubSpacing
import com.music.spotui.ui.theme.OrpheusHubTypography
import com.music.spotui.ui.theme.OrpheusLyreMark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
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
    var spotifyRefreshing by remember { mutableStateOf(false) }
    var homeStatsEnabled by remember { mutableStateOf(isHomeStatsRowEnabled(context)) }
    val libraryIdentity = com.music.spotui.data.repository.buildLibraryIdentityKey(account)
    // Posted from composition effects, not read during composition.
    val libraryState by com.music.spotui.data.repository.HubLibraryStore.state.collectAsState()
    val ytmLikedLabelOverride = if (libraryState.accountKey == libraryIdentity) {
        libraryState.ytmLikedCountLabel(fallbackDeclared = state.ytmLikedCount)
    } else {
        state.ytmLikedCount?.toString()
    }
    WarmLibraryCovers(libraryIdentity)
    var homeStatsSummary by remember(libraryIdentity) { mutableStateOf<HomeStatsSummary?>(null) }
    val pinnedRefs by HubFeedPrefs.pinned.collectAsState()
    val sessionMixSeed = rememberSaveable { (System.currentTimeMillis() / 60_000L) xor 0x5A17L }
    val likedMixCovers = rememberLikedMixCovers(account.spotifyConnected, account.ytmConnected, sessionMixSeed)

    val pinnedSections = remember(pinnedRefs, state) {
        DualHomeRepository.pinnedSections(pinnedRefs, state)
    }

    val dailyTodayShelves = remember(state, pinnedRefs) {
        DualHomeRepository.dailyTodayShelves(pinnedRefs, state, maxRows = 10)
    }

    val listState = rememberLazyListState()
    // Keep the user's scrolled viewport anchored when History inserts above recommendations.
    var hadHistory by remember { mutableStateOf(state.recentlyPlayed.isNotEmpty()) }
    val hasHistoryNow = state.recentlyPlayed.isNotEmpty()
    LaunchedEffect(hasHistoryNow) {
        if (!hadHistory && hasHistoryNow && listState.firstVisibleItemIndex > 0) {
            val anchorIndex = listState.firstVisibleItemIndex
            val anchorOffset = listState.firstVisibleItemScrollOffset
            val anchorKey = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == anchorIndex }?.key
            if (anchorKey != null) {
                androidx.compose.runtime.withFrameNanos { }
                val newIdx = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == anchorKey }?.index
                    ?: (anchorIndex + 2)
                if (newIdx != listState.firstVisibleItemIndex) {
                    listState.scrollToItem(newIdx, anchorOffset)
                }
            }
        }
        hadHistory = hasHistoryNow
    }
    val coverRows = remember(pinnedSections, dailyTodayShelves, state) {
        buildList {
            val activeMood = state.hubActiveMood
            if (activeMood != HubHomeMood.ALL) {
                state.hubMoodShelves.forEach { add("mood-${activeMood.id}-${it.service}-${it.id}" to it.leadingCovers()) }
            }
            if (state.recentlyPlayed.isNotEmpty()) {
                add("history-shelf" to state.recentlyPlayed.take(12).map { it.coverUri }.filter { it.isNotBlank() })
            }
            val realMainRecs = state.mainRecommendations.filterNot { it.isMissingSpotifyMix() }
            realMainRecs.chunked(2).forEach { chunk ->
                val rowKey = "main-row-${chunk.joinToString("-") { "${it.service}-${it.id}" }}"
                add(rowKey to chunk.map { it.coverUri }.filter { it.isNotBlank() })
            }
            add("sp-shelf" to state.spotifyShelf.take(4).map { it.coverUri })
            add("ytm-shelf" to state.ytmShelf.take(4).map { it.coverUri })
            add("my-cats-hdr" to emptyList())
            pinnedSections.forEach { add("pin-${it.service}-${it.id}" to it.leadingCovers()) }
            add("today-hdr" to emptyList())
            dailyTodayShelves.forEach { add("today-${it.service}-${it.id}" to it.leadingCovers()) }
            add("listen-again-shelf" to state.ytmListenAgain.take(4).map { it.coverUri })
        }
    }
    WarmShelfCovers(listState, coverRows)
    var prevAccounts by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    var lastResume by remember { mutableStateOf<Long?>(null) }
    // A single owner cancels obsolete reads on account change and on return from the report.
    LaunchedEffect(libraryIdentity, lastResume, homeStatsEnabled) {
        if (!homeStatsEnabled) {
            homeStatsSummary = null
            return@LaunchedEffect
        }
        homeStatsSummary = withContext(Dispatchers.IO) {
            computeHomeStatsSummary(
                events = ListenHistory.allEvents(),
                profileId = ListenHistory.currentProfileId(),
                ytmProfileId = ListenHistory.currentYtmAccountKey(),
            )
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = lastResume
        lastResume = now
        homeStatsEnabled = isHomeStatsRowEnabled(context)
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
        DualHomeRepository.loadHome(force = changed)
    }
    LaunchedEffect(spotifyReady, account.spotifyConnected, state.loading) {
        if (spotifyReady && account.spotifyConnected && !state.loading &&
            (state.spotifySections.isEmpty() || state.spotifyMixLoadState == SpotifyMixLoadState.UNAVAILABLE)
        ) {
            DualHomeRepository.refreshSpotifySectionIfMissing()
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

    fun retrySpotifySection() {
        if (spotifyRefreshing) return
        spotifyRefreshing = true
        scope.launch {
            try {
                DualHomeRepository.refreshSpotifySectionIfMissing(force = true)
            } finally {
                spotifyRefreshing = false
            }
        }
    }
    fun startCombinedMix() {
        if (combinedMixLoading) return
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
    fun openHomeCard(card: DualRecCard) {
        if (card.isMissingSpotifyMix()) {
            // A placeholder ID cannot be opened as a playlist or as the user's likes.
            retrySpotifySection()
            return
        }
        if (card.kind == MediaKind.TRACK) SongPlayer.setEntryContext(EntryContext.HOME)
        YtmPlayback.openRecCard(navController, card)
    }
    fun openHomeRecent(item: DualRecentItem) {
        if (item.kind == MediaKind.TRACK) SongPlayer.setEntryContext(EntryContext.HOME)
        YtmPlayback.openRecentItem(navController, item)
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
                HubHomeTopBar(
                    avatarUrl = ProfileCache.imageUrl,
                    initial = initial,
                    onSettingsClick = { navController.navigate(Routes.Settings.route) },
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
                val activeMoodLabel = hubMoodDisplayLabel(activeMood)
                item(key = "mood-hero") {
                    HubHomeHeroWaveCard(
                        title = activeMoodLabel,
                        subtitle = "Подборка под настроение",
                        onClick = {
                            aiInitialPrompt = activeMood.aiPrompt
                            showAiSheet = true
                        },
                        modifier = Modifier.padding(horizontal = OrpheusHubSpacing.HorizontalPadding),
                    )
                }
                item(key = "mood-flow-actions") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
                    ) {
                        Text(
                            text = "Под настроение",
                            color = OrpheusColors.TextPrimary,
                            style = OrpheusHubTypography.SectionTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            contentAlignment = Alignment.CenterEnd,
                            modifier = Modifier
                                .heightIn(min = OrpheusHubSpacing.MinTouchTarget)
                                .clickable {
                                    navController.navigate(categoryRoute(activeMood.label, activeMood.label))
                                }
                                .padding(start = 12.dp),
                        ) {
                            Text(
                                text = "Каталог ›",
                                color = OrpheusHubColors.Coral,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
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
                                .padding(horizontal = 24.dp, vertical = 28.dp),
                        ) {
                            Text(
                                text = "Для категории «$activeMoodLabel» пока не нашлось полок",
                                color = OrpheusColors.TextSecondary,
                                fontSize = 13.5.sp,
                            )
                            Text(
                                text = "Запустите «$activeMoodLabel» выше или выберите «Всё»",
                                color = OrpheusColors.TextMuted,
                                fontSize = 12.sp,
                            )
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(OrpheusHubColors.SurfaceRaised)
                                    .clickable { scope.launch { DualHomeRepository.selectHubMood(HubHomeMood.ALL) } }
                                    .padding(horizontal = 18.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = "Показать «Всё»",
                                    color = OrpheusHubColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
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

            item(key = "hero-wave") {
                HubHomeHeroWaveCard(
                    title = "Моя волна",
                    subtitle = "По вашему вкусу",
                    onClick = {
                        navController.navigate(Routes.AiDj.route) {
                            launchSingleTop = true
                        }
                    },
                    modifier = Modifier.padding(horizontal = OrpheusHubSpacing.HorizontalPadding),
                )
            }

            if (account.spotifyConnected || account.ytmConnected) {
                item(key = "liked-pair") {
                    HubLikedPairRow(
                        state = state,
                        ytmLikedLabelOverride = ytmLikedLabelOverride,
                        spotifyConnected = account.spotifyConnected,
                        ytmConnected = account.ytmConnected,
                        onSpotifyLiked = { navController.navigate(Routes.Liked.route) },
                        onYtmLiked = { navController.navigate(Routes.LikedYtm.route) },
                        modifier = Modifier
                            .padding(horizontal = OrpheusHubSpacing.HorizontalPadding)
                            .padding(top = 12.dp),
                    )
                }
                item(key = "liked-mix") {
                    LikedMixCard(
                        title = "Микс любимых",
                        subtitle = likedMixSubtitle(account.spotifyConnected, account.ytmConnected),
                        covers = likedMixCovers,
                        loading = combinedMixLoading,
                        onClick = ::startCombinedMix,
                        testTag = "hub_mix_b_card",
                        modifier = Modifier
                            .padding(horizontal = OrpheusHubSpacing.HorizontalPadding)
                            .padding(top = 10.dp),
                    )
                }
            }

            if (state.recentlyPlayed.isNotEmpty()) {
                item(key = "history-header") {
                    SectionHeaderRow(
                        title = "История",
                        actionLabel = "Все ›",
                        onAction = { navController.navigate(historyCardDestination(account)) },
                    )
                }
                item(key = "history-shelf") {
                    HubHistoryShelf(
                        items = state.recentlyPlayed.take(12),
                        onClick = ::openHomeRecent,
                    )
                }
            }

            val realMainRecs = state.mainRecommendations.filterNot { it.isMissingSpotifyMix() }
            val hasRealSpMixes = realMainRecs.any { it.service == ServiceSource.SPOTIFY }
            val showSpMixLoading = account.spotifyConnected && !hasRealSpMixes &&
                (state.spotifyMixLoadState == SpotifyMixLoadState.LOADING ||
                    (state.loading && state.spotifyMixLoadState == SpotifyMixLoadState.IDLE))
            val showSpMixUnavailable = account.spotifyConnected && !hasRealSpMixes &&
                !showSpMixLoading &&
                state.spotifyMixLoadState == SpotifyMixLoadState.UNAVAILABLE
            val mainRecSlots: List<HubMainRecSlot> = buildList {
                realMainRecs.forEach { add(HubMainRecSlot.Card(it)) }
                if (showSpMixLoading) {
                    add(HubMainRecSlot.Loading("sp-loading-0"))
                    add(HubMainRecSlot.Loading("sp-loading-1"))
                } else if (showSpMixUnavailable) {
                    add(
                        HubMainRecSlot.Unavailable(
                            stableKey = "sp-unavailable",
                            message = state.spotifySectionError ?: "Подборки Spotify недоступны",
                        ),
                    )
                }
            }

            if (mainRecSlots.isNotEmpty()) {
                item(key = "main-recs-header") {
                    SectionHeaderRow(title = "Главные рекомендации", actionLabel = null, onAction = {})
                }
                val rows = mainRecSlots.chunked(2)
                items(
                    count = rows.size,
                    key = { idx ->
                        "main-row-${rows[idx].joinToString("-") { it.stableKey }}"
                    },
                ) { idx ->
                    val rowSlots = rows[idx]
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        rowSlots.forEach { slot ->
                            when (slot) {
                                is HubMainRecSlot.Card -> HubRecCardTile(
                                    card = slot.card,
                                    modifier = Modifier.weight(1f),
                                    showServiceBadge = false,
                                    showSubtitleServiceIcon = true,
                                    onClick = { openHomeCard(slot.card) },
                                )
                                is HubMainRecSlot.Loading -> HubRecCardShimmerTile(
                                    modifier = Modifier.weight(1f),
                                )
                                is HubMainRecSlot.Unavailable -> HubSpotifyUnavailableTile(
                                    message = slot.message,
                                    retrying = spotifyRefreshing,
                                    onRetry = ::retrySpotifySection,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        if (rowSlots.size == 1) Spacer(Modifier.weight(1f))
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
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(OrpheusHubRadii.Action))
                                    .background(OrpheusHubColors.SurfaceRaised)
                                    .clickable { showFeedEditor = true }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = "Изменить",
                                    color = OrpheusHubColors.Coral,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                if (pinnedSections.isEmpty()) {
                    item(key = "my-cats-empty") {
                        Text(
                            text = "Нажми «Изменить», чтобы закрепить нужные полки из Spotify или YouTube Music",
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
            if (homeStatsEnabled) {
                item(key = "home-stats-row") {
                    HubHomeStatsRow(
                        summary = homeStatsSummary,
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
                                text = "Новая подборка каждые три дня",
                                color = OrpheusColors.TextMuted,
                                fontSize = 11.5.sp,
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

            if (state.ytmListenAgain.isNotEmpty()) {
                item(key = "listen-again-shelf") {
                    val listenAgainSection = remember(state.ytmListenAgain) {
                        DualRecSection(
                            id = "hub-listen-again",
                            title = "Послушать ещё раз",
                            service = ServiceSource.YTM,
                            cards = state.ytmListenAgain.take(12),
                            layoutKind = ShelfLayoutKind.CARDS,
                        )
                    }
                    ShelfSection(
                        section = listenAgainSection,
                        style = ShelfStyle.HUB,
                        headerAction = {
                            ShelfHeaderActionText(
                                label = "Все ›",
                                onClick = { navController.navigate(historyCardDestination(account)) },
                            )
                        },
                        onCardClick = ::openHomeCard,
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
    val dayLabels: List<String> = emptyList(),
)

internal fun russianShortWeekday(day: DayOfWeek): String = when (day) {
    DayOfWeek.MONDAY -> "Пн"
    DayOfWeek.TUESDAY -> "Вт"
    DayOfWeek.WEDNESDAY -> "Ср"
    DayOfWeek.THURSDAY -> "Чт"
    DayOfWeek.FRIDAY -> "Пт"
    DayOfWeek.SATURDAY -> "Сб"
    DayOfWeek.SUNDAY -> "Вс"
}

internal fun hubMoodDisplayLabel(mood: HubHomeMood): String = when (mood) {
    HubHomeMood.NIGHT_DRIVE -> "Вечер"
    else -> mood.label
}

private sealed interface HubMainRecSlot {
    val stableKey: String

    data class Card(val card: DualRecCard) : HubMainRecSlot {
        override val stableKey: String = "${card.service}-${card.id}"
    }

    data class Loading(override val stableKey: String) : HubMainRecSlot

    data class Unavailable(override val stableKey: String, val message: String) : HubMainRecSlot
}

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
    ytmProfileId: String? = null,
): HomeStatsSummary? {
    val report = ListeningAnalytics.buildReport(
        events, StatsPeriod.Last7Days, today = today, profileId = profileId, ytmProfileId = ytmProfileId,
    )
    if (report.earliestRecordedDate == null) return null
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
    val labels = (0..6).map { offset ->
        russianShortWeekday(today.minusDays((6 - offset).toLong()).dayOfWeek)
    }
    return HomeStatsSummary(
        subtitle = "${formatRussianDuration(report.totalMinutes)} за 7 дней",
        totalMinutes = report.totalMinutes,
        dailyBarFractions = fractions,
        dailyMinutes = rawMins,
        dayLabels = labels,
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
    summary: HomeStatsSummary?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val defaultDays = remember { listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс") }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = OrpheusHubSpacing.HorizontalPadding)
            .clip(RoundedCornerShape(OrpheusHubRadii.Action))
            .background(OrpheusHubColors.SurfaceRaised)
            .testTag("hub_home_stats_row")
            .pressable(0.985f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = if (summary == null) "Статистика" else "Моя неделя",
                color = OrpheusHubColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "›",
                color = OrpheusHubColors.Coral,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = summary?.subtitle ?: "Открыть статистику прослушиваний",
            color = OrpheusHubColors.TextSecondary,
            style = OrpheusHubTypography.TabularMeta.copy(
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (summary == null) return@Column
        Spacer(Modifier.height(12.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.fillMaxWidth(),
        ) {
            summary.dailyBarFractions.take(7).forEachIndexed { index, frac ->
                val minutes = summary.dailyMinutes.getOrNull(index)
                val isEmpty = (minutes != null && minutes <= 0L) || frac <= 0f
                val dayLabel = summary.dayLabels.getOrNull(index) ?: defaultDays.getOrElse(index) { "" }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        contentAlignment = Alignment.BottomCenter,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        if (isEmpty) {
                            // Zero-day keeps its weekday label with NO fake bar height.
                            Box(
                                modifier = Modifier
                                    .width(10.dp)
                                    .height(0.dp)
                                    .testTag("hub_week_day_${index}_empty"),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .width(10.dp)
                                    .height((48f * frac.coerceIn(0.08f, 1f)).dp.coerceAtLeast(3.dp))
                                    .testTag("hub_week_day_$index")
                                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                                    .background(OrpheusHubColors.StatsBarCoral),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = dayLabel,
                        color = OrpheusHubColors.TextMuted,
                        style = OrpheusHubTypography.TabularMeta.copy(fontSize = 11.sp),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun HubHomeTopBar(
    avatarUrl: String?,
    initial: String,
    onSettingsClick: () -> Unit,
    onAvatarClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF151926)),
            ) {
                OrpheusLyreMark(modifier = Modifier.size(20.dp), strokeWidth = 32f)
            }
            Text(
                text = "Orpheus",
                color = OrpheusColors.TextPrimary,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onSettingsClick,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Настройки",
                    tint = OrpheusColors.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            OrpheusProfileAvatar(
                avatarUrl = avatarUrl,
                initial = initial,
                onClick = onAvatarClick,
            )
        }
    }
}

@Composable
private fun HubHomeHeroWaveCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 148.dp)
            .testTag("hub_hero_my_wave")
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF30192E),
                        Color(0xFF36172F),
                        Color(0xFF281430),
                        Color(0xFF140F29),
                    ),
                ),
            )
            .pressable(0.985f, onClick = onClick),
    ) {
        HeroWaveRibbonCanvas(modifier = Modifier.matchParentSize())
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 148.dp)
                .padding(18.dp),
        ) {
            Column(
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 112.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0x40000000))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    AiWaveformGlyph(
                        color = OrpheusHubColors.Coral,
                        modifier = Modifier.size(16.dp, 12.dp),
                    )
                    Text(
                        text = "ИИ DJ",
                        color = Color.White.copy(alpha = 0.94f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                Column(modifier = Modifier.padding(top = 18.dp)) {
                    Text(
                        text = title,
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Запустить $title"
                    },
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color(0xFF1A1024),
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

@Composable
private fun HeroWaveRibbonCanvas(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x88CB227D), Color.Transparent),
                center = Offset(w * 0.72f, h * 0.45f),
                radius = maxOf(w, h) * 0.55f,
            ),
            radius = maxOf(w, h) * 0.55f,
            center = Offset(w * 0.72f, h * 0.45f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x88783DFF), Color.Transparent),
                center = Offset(w * 0.98f, h * 0.12f),
                radius = maxOf(w, h) * 0.45f,
            ),
            radius = maxOf(w, h) * 0.45f,
            center = Offset(w * 0.98f, h * 0.12f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x44FF453D), Color.Transparent),
                center = Offset(w * 0.42f, h * 0.92f),
                radius = maxOf(w, h) * 0.45f,
            ),
            radius = maxOf(w, h) * 0.45f,
            center = Offset(w * 0.42f, h * 0.92f),
        )
        val path = Path()
        val colors = listOf(
            Color(0x40FF8A42),
            Color(0x66FF275C),
            Color(0x55DE277B),
            Color(0x557540FF),
        )
        for (n in 0 until 18) {
            val f = n / 17f
            val alpha = 0.20f + 0.45f * kotlin.math.sin(f * Math.PI).toFloat()
            val strokeColor = colors[n % colors.size].copy(alpha = alpha)
            path.reset()
            path.moveTo(w * 0.20f, h * 0.95f)
            path.cubicTo(
                w * 0.50f, h * (0.98f - f * 0.22f),
                w * (0.48f + f * 0.18f), h * (0.08f + f * 0.72f),
                w * (0.68f + f * 0.08f), h * (0.34f + f * 0.30f),
            )
            path.cubicTo(
                w * 0.84f, h * (0.50f + f * 0.06f),
                w * (0.88f + f * 0.10f), h * (0.85f - f * 0.55f),
                w * 1.04f, h * (0.14f + f * 0.50f),
            )
            drawPath(
                path = path,
                color = strokeColor,
                style = Stroke(width = if (n % 3 == 0) 2.2.dp.toPx() else 1.2.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        drawRect(
            brush = Brush.horizontalGradient(
                0f to Color(0xCC241226),
                0.42f to Color(0x88241226),
                0.78f to Color.Transparent,
            ),
        )
    }
}

@Composable
private fun HubLikedPairRow(
    state: DualHomeState,
    ytmLikedLabelOverride: String? = state.ytmLikedCount?.toString(),
    spotifyConnected: Boolean,
    ytmConnected: Boolean,
    onSpotifyLiked: () -> Unit,
    onYtmLiked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Hide unavailable service without leaving an empty half-row.
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        if (spotifyConnected) {
            Box(modifier = Modifier.weight(1f)) {
                BentoLikedTile(
                    title = "Любимые",
                    subtitle = state.spotifyLikedCount?.let { "Spotify · $it" } ?: "Spotify",
                    bgColor = OrpheusHubColors.SpotifyLikedBg,
                    heartColor = OrpheusHubColors.SpotifyLikedAccent,
                    subtitleColor = OrpheusHubColors.SpotifyLikedAccent,
                    downloaded = OfflineCollections.summary("spotify:collection:tracks").isFullyDownloaded,
                    onClick = onSpotifyLiked,
                )
            }
        }
        if (ytmConnected) {
            Box(modifier = Modifier.weight(1f)) {
                BentoLikedTile(
                    title = "Любимые",
                    subtitle = ytmLikedLabelOverride?.let { "YouTube Music · $it" } ?: "YouTube Music",
                    bgColor = OrpheusHubColors.YtmLikedBg,
                    heartColor = OrpheusHubColors.YtmLikedAccent,
                    subtitleColor = OrpheusHubColors.YtmLikedAccent,
                    downloaded = OfflineCollections.summary("ytmusic:collection:liked").isFullyDownloaded,
                    onClick = onYtmLiked,
                )
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HubHistoryShelf(
    items: List<DualRecentItem>,
    onClick: (DualRecentItem) -> Unit,
) {
    val coverDp = 112.dp
    val decodePx = with(LocalDensity.current) { coverDp.roundToPx().coerceAtLeast(120) }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        itemsIndexed(
            items = items,
            key = { index, item -> "hist-${item.service}-${item.uri.ifBlank { item.id }}-$index" },
        ) { _, item ->
            val resolvedCover = remember(item.coverUri) { spotifyImageUrl(item.coverUri) ?: item.coverUri }
            Column(
                modifier = Modifier
                    .width(coverDp)
                    .pressable(0.97f) { onClick(item) },
            ) {
                Box(
                    modifier = Modifier
                        .size(coverDp)
                        .clip(RoundedCornerShape(OrpheusHubRadii.Cover))
                        .background(OrpheusHubColors.SurfaceRaised),
                ) {
                    if (resolvedCover.isNotBlank()) {
                        GlideImage(
                            transition = CrossFade,
                            model = resolvedCover,
                            contentDescription = item.title,
                            contentScale = ContentScale.Crop,
                            requestBuilderTransform = { builder -> builder.override(decodePx, decodePx) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            text = item.title.uppercase(),
                            color = OrpheusColors.TextPrimary.copy(alpha = 0.85f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp),
                    ) {
                        ServiceCornerBadge(item.service)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = item.title,
                    color = OrpheusColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = item.artist.ifBlank { item.subtitle }
                if (sub.isNotBlank()) {
                    Text(
                        text = sub,
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun HubRecCardShimmerTile(modifier: Modifier = Modifier) {
    val reduceMotion = rememberReduceMotion()
    val alpha = if (reduceMotion) {
        0.55f
    } else {
        val transition = rememberInfiniteTransition(label = "spMixShimmer")
        transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.8f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1000, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "spMixShimmerAlpha",
        ).value
    }
    Column(modifier = modifier.testTag("hub_spotify_mix_shimmer")) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(OrpheusHubRadii.Cover))
                .background(OrpheusHubColors.SurfaceRaised.copy(alpha = alpha)),
        )
        Spacer(Modifier.height(7.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth(0.75f)
                .height(13.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(OrpheusHubColors.SurfaceRaised.copy(alpha = alpha)),
        )
        Spacer(Modifier.height(5.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth(0.50f)
                .height(10.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(OrpheusHubColors.SurfaceRaised.copy(alpha = alpha * 0.8f)),
        )
    }
}

@Composable
private fun HubSpotifyUnavailableTile(
    message: String,
    retrying: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .testTag("hub_spotify_mix_unavailable")
            .clip(RoundedCornerShape(OrpheusHubRadii.Cover))
            .background(Color(0xFF141D19))
            .border(1.dp, OrpheusColors.SpotifyBrand.copy(alpha = 0.25f), RoundedCornerShape(OrpheusHubRadii.Cover))
            .padding(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ServiceInlineIcon(service = ServiceSource.SPOTIFY, size = 14.dp)
            Text(
                text = "Spotify",
                color = OrpheusColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            text = message,
            color = OrpheusColors.TextSecondary,
            fontSize = 11.5.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(OrpheusHubColors.SurfaceRaised)
                .clickable(enabled = !retrying, onClick = onRetry)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            if (retrying) {
                CircularProgressIndicator(
                    color = OrpheusColors.SpotifyBrand,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(14.dp),
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = OrpheusColors.TextPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Повторить",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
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
        val decodePx = with(LocalDensity.current) { 32.dp.roundToPx().coerceAtLeast(64) }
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
                    requestBuilderTransform = { builder -> builder.override(decodePx, decodePx) },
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
                    requestBuilderTransform = { builder -> builder.override(decodePx, decodePx) },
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
                    text = hubMoodDisplayLabel(mood),
                    color = if (active) Color(0xFF200913) else OrpheusColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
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

@OptIn(ExperimentalGlideComposeApi::class)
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
        } else {
            val resolvedCover = remember(card.coverUri) { spotifyImageUrl(card.coverUri) ?: card.coverUri }
            val decodePx = with(LocalDensity.current) { 200.dp.roundToPx().coerceAtLeast(240) }
            Box(
                modifier = square
                    .clip(RoundedCornerShape(OrpheusHubRadii.Cover))
                    .background(Color(card.fallbackColorArgb)),
            ) {
                if (resolvedCover.isNotBlank()) {
                    GlideImage(
                        transition = CrossFade,
                        model = resolvedCover,
                        contentDescription = card.title,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = { builder -> builder.override(decodePx, decodePx) },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (card.title.isNotBlank()) {
                    Text(
                        text = card.title.uppercase(),
                        color = OrpheusColors.TextPrimary.copy(alpha = 0.88f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 15.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(13.dp),
                    )
                }
                if (showServiceBadge) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp),
                    ) {
                        ServiceCornerBadge(card.service)
                    }
                }
            }
        }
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
