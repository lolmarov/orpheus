package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.CollectionCompositionInput
import com.music.spotui.data.local.HubDownloadedFilterEngine
import com.music.spotui.data.local.HubLibraryFacets
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import com.music.spotui.data.local.HubLibraryNavigation
import com.music.spotui.data.local.HubLibrarySort
import com.music.spotui.data.local.HubLibrarySortEngine
import com.music.spotui.data.local.HubRecentOpenedStore
import com.music.spotui.data.local.canonicalLibraryCollectionUri
import com.music.spotui.data.offline.DownloadErrorReason
import com.music.spotui.data.offline.FlacMissReason
import com.music.spotui.data.offline.OfflineCollection
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import com.music.spotui.data.offline.SnapshotUpdateStatus
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.data.offline.isYtmKey
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.CrossServiceFeatures
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.HubLibraryStore
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.buildLibraryIdentityKey
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.OfflineSwitchController
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.DownloadBadge
import com.music.spotui.ui.components.LookSheet
import com.music.spotui.ui.components.OrpheusProfileAvatar
import com.music.spotui.ui.components.SearchClearButton
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.spotifyImageUrl
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.OrpheusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Screen 19: Orpheus Hub Library.
 * - 3 combinable facet pills: `Скачанное` · `Сервис ⌄` · `Тип ⌄`
 * - Pinned duo on top: `Любимые Spotify` + `Любимые YT Music`
 * - No local playlists
 * - 4-mode sort (`Недавние ⌄` by `lastOpenedAt` + interleaved unopened items, `По сервисам`,
 *   `А–Я`, `Сначала скачанные`), while service-only filter keeps native service order.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun HubLibraryScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val account by AccountRepository.status.collectAsState()

    var downloadedOnly by rememberSaveable { mutableStateOf(false) }
    val navDownloadRequestVersion = HubLibraryNavigation.requestVersion
    LaunchedEffect(navDownloadRequestVersion) {
        if (HubLibraryNavigation.consumeDownloadedFilterRequest()) {
            downloadedOnly = true
        }
    }
    LaunchedEffect(downloadedOnly) {
        HubLibraryNavigation.setDownloadedFilterActive(downloadedOnly)
    }
    DisposableEffect(Unit) {
        onDispose { HubLibraryNavigation.setDownloadedFilterActive(false) }
    }
    var serviceFilter by rememberSaveable { mutableStateOf<ServiceSource?>(null) }
    var kindFilter by rememberSaveable { mutableStateOf<HubLibraryKind?>(null) }
    val facets = HubLibraryFacets(
        downloadedOnly = downloadedOnly,
        service = serviceFilter,
        kind = kindFilter,
    )
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sortSheetOpen by remember { mutableStateOf(false) }
    var serviceSheetOpen by remember { mutableStateOf(false) }
    var kindSheetOpen by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var combinedMixLoading by remember { mutableStateOf(false) }
    val combinedMixSeed = rememberSaveable { (System.currentTimeMillis() / 60_000L) xor 0x5A17L }
    val accountKey = buildLibraryIdentityKey(account)

    // Synchronously seed from the process-scoped store on frame 1 (zero "Найдено 2" flash on re-entry).
    val initialSnapshot = remember(accountKey) {
        HubLibraryStore.activateAccount(accountKey, account)
    }
    val storeState by HubLibraryStore.state.collectAsState()
    val activeState = if (storeState.accountKey == accountKey) storeState else initialSnapshot
    val rawItems = activeState.items
    val offlineSummaries = activeState.offlineSummaries
    val loading = activeState.loading
    val listState = rememberSaveable(accountKey, saver = LazyListState.Saver) {
        LazyListState(initialSnapshot.scrollIndex, initialSnapshot.scrollOffset)
    }

    val sort = HubRecentOpenedStore.sort
    val storeVersion = HubRecentOpenedStore.version

    DisposableEffect(accountKey, listState) {
        onDispose {
            HubLibraryStore.saveScrollPosition(
                accountKey = accountKey,
                index = listState.firstVisibleItemIndex,
                offset = listState.firstVisibleItemScrollOffset,
            )
        }
    }

    LaunchedEffect(listState) {
        TabReselect.library.collect {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }

    LaunchedEffect(accountKey) {
        snapshotFlow {
            val tracked = OfflineCollections.collections.values.toList()
            val downloadedIds = OfflineStore.tracks.keys.toSet()
            tracked to downloadedIds
        }
            .map { (tracked, downloadedIds) ->
                HubLibraryStore.updateOfflineInputs(
                    accountKey = accountKey,
                    trackedCollections = tracked.map(::toCollectionCompositionInput),
                    downloadedTrackIds = downloadedIds,
                )
            }
            .flowOn(Dispatchers.Default)
            .collect()
    }

    LaunchedEffect(accountKey) {
        HubRecentOpenedStore.init(context)
        ProfileCache.ensure(context)
        HubLibraryStore.refresh(accountKey, account, force = false)
    }

    val preparedItems by remember(rawItems, offlineSummaries, storeVersion) {
        derivedStateOf {
            rawItems.map { item ->
                val openedAt = HubRecentOpenedStore.lastOpenedAt(item.uri)
                val snap = offlineSummaries[canonicalLibraryCollectionUri(item.uri)]
                val withOpened = if (openedAt == item.lastOpenedAt) item else item.copy(lastOpenedAt = openedAt)
                if (snap != null) {
                    withOpened.withOfflineSnapshot(snap)
                } else {
                    withOpened.copy(
                        isDownloaded = false,
                        downloadedCount = 0,
                        totalCount = 0,
                        offlineSnapshot = null,
                    )
                }
            }
        }
    }

    val shown by remember(preparedItems, facets, sort, query) {
        derivedStateOf {
            HubLibrarySortEngine.arrange(preparedItems, facets, sort, query)
        }
    }
    val downloadedState by remember(accountKey, preparedItems, facets, sort, query) {
        derivedStateOf {
            val _tracksVer = OfflineStore.tracksVersion
            val _statusVer = OfflineStore.statusVersion
            HubDownloadedFilterEngine.compute(
                accountKey = accountKey,
                collections = preparedItems,
                tracks = OfflineStore.tracks.values.toList(),
                requests = OfflineDownloader.requests.values.toList(),
                statuses = OfflineStore.status.toMap(),
                facets = facets,
                sort = sort,
                query = query,
            )
        }
    }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { selectedSong ->
        SongOptionsSheet(
            song = selectedSong,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    if (sortSheetOpen) {
        LookSheet(
            onDismissRequest = { sortSheetOpen = false },
            containerColor = OrpheusColors.Surface,
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "Сортировка",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                HubLibrarySort.entries.forEach { option ->
                    HubSheetOptionRow(
                        label = hubSortLabel(option),
                        selected = sort == option,
                    ) {
                        HubRecentOpenedStore.chooseSort(option)
                        sortSheetOpen = false
                    }
                }
            }
        }
    }

    if (serviceSheetOpen) {
        LookSheet(
            onDismissRequest = { serviceSheetOpen = false },
            containerColor = OrpheusColors.Surface,
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "Сервис",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                HubSheetOptionRow(
                    label = "Оба сервиса",
                    selected = serviceFilter == null,
                ) {
                    serviceFilter = null
                    serviceSheetOpen = false
                }
                HubSheetOptionRow(
                    label = "Spotify",
                    selected = serviceFilter == ServiceSource.SPOTIFY,
                    dotColor = OrpheusColors.SpotifyBrand,
                ) {
                    serviceFilter = ServiceSource.SPOTIFY
                    serviceSheetOpen = false
                }
                HubSheetOptionRow(
                    label = "YT Music",
                    selected = serviceFilter == ServiceSource.YTM,
                    dotColor = OrpheusColors.YouTubeMusicBrand,
                ) {
                    serviceFilter = ServiceSource.YTM
                    serviceSheetOpen = false
                }
            }
        }
    }

    if (kindSheetOpen) {
        LookSheet(
            onDismissRequest = { kindSheetOpen = false },
            containerColor = OrpheusColors.Surface,
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "Тип",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                HubSheetOptionRow(
                    label = "Все типы",
                    selected = kindFilter == null,
                ) {
                    kindFilter = null
                    kindSheetOpen = false
                }
                HubSheetOptionRow(
                    label = "Плейлисты",
                    selected = kindFilter == HubLibraryKind.PLAYLIST,
                ) {
                    kindFilter = HubLibraryKind.PLAYLIST
                    kindSheetOpen = false
                }
                HubSheetOptionRow(
                    label = "Альбомы",
                    selected = kindFilter == HubLibraryKind.ALBUM,
                ) {
                    kindFilter = HubLibraryKind.ALBUM
                    kindSheetOpen = false
                }
                HubSheetOptionRow(
                    label = "Артисты",
                    selected = kindFilter == HubLibraryKind.ARTIST,
                ) {
                    kindFilter = HubLibraryKind.ARTIST
                    kindSheetOpen = false
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.Background)
            .statusBarsPadding(),
    ) {
        // Header: "Медиатека" + Search + Avatar (-> Settings)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(
                text = "Медиатека",
                color = OrpheusColors.TextPrimary,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "Поиск в медиатеке",
                tint = if (searchOpen) OrpheusColors.AccentCoral else OrpheusColors.TextPrimary,
                modifier = Modifier
                    .pressable(0.92f) {
                        searchOpen = !searchOpen
                        if (!searchOpen) query = ""
                    }
                    .padding(end = 14.dp)
                    .size(22.dp),
            )
            val initial = ProfileCache.name?.trim()?.firstOrNull()?.uppercase()
                ?: account.ytmUser?.trim()?.firstOrNull()?.uppercase()
                ?: "M"
            OrpheusProfileAvatar(
                avatarUrl = ProfileCache.imageUrl,
                initial = initial,
                onClick = { navController.navigate(Routes.Settings.route) },
            )
        }

        // 3 combinable facet pills: Скачанное · Сервис ⌄ · Тип ⌄
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 10.dp),
        ) {
            HubLibFacetPill(
                label = "Скачанное",
                active = downloadedOnly,
                showCheckWhenActive = true,
                showDropdownArrow = false,
                onClick = { downloadedOnly = !downloadedOnly },
            )
            HubLibFacetPill(
                label = when (serviceFilter) {
                    ServiceSource.SPOTIFY -> "Spotify"
                    ServiceSource.YTM -> "YT Music"
                    null -> "Сервис"
                },
                active = serviceFilter != null,
                showCheckWhenActive = false,
                showDropdownArrow = true,
                activeBg = when (serviceFilter) {
                    ServiceSource.SPOTIFY -> OrpheusColors.SpotifyBrand
                    ServiceSource.YTM -> Color(0xFFE11D48)
                    null -> FACET_ACTIVE_BG
                },
                activeFg = when (serviceFilter) {
                    ServiceSource.SPOTIFY -> Color(0xFF071A0E)
                    ServiceSource.YTM -> Color.White
                    null -> FACET_ACTIVE_FG
                },
                onClick = { serviceSheetOpen = true },
            )
            HubLibFacetPill(
                label = when (kindFilter) {
                    HubLibraryKind.PLAYLIST -> "Плейлисты"
                    HubLibraryKind.ALBUM -> "Альбомы"
                    HubLibraryKind.ARTIST -> "Артисты"
                    null -> "Тип"
                },
                active = kindFilter != null,
                showCheckWhenActive = false,
                showDropdownArrow = true,
                onClick = { kindSheetOpen = true },
            )
        }

        // Sort bar + Reset & Count summary
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
        ) {
            val isServiceNative = facets.preservesServiceNativeOrder
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .then(if (isServiceNative) Modifier else Modifier.pressable(0.96f) { sortSheetOpen = true })
                    .padding(vertical = 4.dp),
            ) {
                Text(
                    text = if (isServiceNative) "Порядок сервиса" else hubSortLabel(sort),
                    color = if (isServiceNative) OrpheusColors.TextSecondary else OrpheusColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!isServiceNative) {
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = OrpheusColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (!facets.isDefault) {
                Text(
                    text = "Сбросить",
                    color = OrpheusColors.AccentCoral,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .pressable(0.95f) {
                            downloadedOnly = false
                            serviceFilter = null
                            kindFilter = null
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            if (!loading || activeState.hasCatalogData || downloadedOnly) {
                val resultCount = if (downloadedOnly) {
                    downloadedState.collections.size + downloadedState.tracks.size
                } else {
                    shown.size
                }
                Text(
                    text = "Найдено $resultCount",
                    color = OrpheusColors.TextSecondary,
                    fontSize = 12.5.sp,
                )
            }
        }

        AnimatedVisibility(visible = searchOpen) {
            val focusRequester = remember { FocusRequester() }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(OrpheusColors.Surface)
                    .padding(horizontal = 12.dp),
            ) {
                Icon(Icons.Default.Search, null, tint = OrpheusColors.TextSecondary, modifier = Modifier.size(18.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    cursorBrush = SolidColor(OrpheusColors.AccentCoral),
                    textStyle = TextStyle(color = OrpheusColors.TextPrimary, fontSize = 14.sp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                        .focusRequester(focusRequester),
                    decorationBox = { inner ->
                        if (query.isEmpty()) Text("Фильтр по названию…", color = OrpheusColors.TextMuted, fontSize = 14.sp)
                        inner()
                    },
                )
                if (query.isNotEmpty()) SearchClearButton(focusRequester, OrpheusColors.TextSecondary) { query = "" }
            }
        }

        val homeState by DualHomeRepository.homeState.collectAsState()
        val paused by OfflineDownloader.pausedState
        val flacSummary by OfflineDownloader.flacSummary
        val outageBatch by OfflineDownloader.outageBatch.collectAsState()
        val nowPlaying by SongPlayer.nowPlaying
        val pendingUpdates by remember {
            derivedStateOf { OfflineCollections.collections.values.filter { it.pendingSnapshot != null } }
        }
        val effectiveLoading = if (downloadedOnly) (loading && downloadedState.showEmptyState) else (loading && shown.isEmpty())
        val effectiveEmpty = if (downloadedOnly) downloadedState.showEmptyState else shown.isEmpty()
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    try {
                        HubLibraryStore.refresh(accountKey, account, force = true)
                    } finally {
                        refreshing = false
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 6.dp, bottom = bottomBarsSpace() + 16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (facets.isDefault && query.isBlank() && (account.spotifyConnected || account.ytmConnected)) {
                    item(key = "combined-liked-mix") {
                        LikedMixCard(
                            title = "Микс любимых",
                            subtitle = likedMixSubtitle(account.spotifyConnected, account.ytmConnected),
                            covers = rememberLikedMixCovers(
                                spotifyConnected = account.spotifyConnected,
                                ytmConnected = account.ytmConnected,
                                sessionSeed = combinedMixSeed,
                            ),
                            loading = combinedMixLoading,
                            onClick = {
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
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                            testTag = "library_liked_mix_card",
                        )
                    }
                }
                val activeOutageBatch = outageBatch
                if (activeOutageBatch != null && activeOutageBatch.count > 0) {
                    val liveStrictMode = runCatching {
                        com.music.spotui.data.preferences.getFlacFallbackMode(context) == com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT
                    }.getOrDefault(activeOutageBatch.strictMode)
                    item(key = "dl-flac-outage-batch") {
                        FlacOutageBatchBanner(
                            batch = activeOutageBatch,
                            strictMode = liveStrictMode,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        )
                    }
                }
                if (downloadedOnly) {
                    if (paused) {
                        item(key = "dl-pause-resume") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 6.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(OrpheusColors.SurfaceRaised)
                                    .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(12.dp))
                                    .pressable(0.98f) { OfflineDownloader.resumeManually() }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Загрузки приостановлены", color = OrpheusColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    Text("Нажмите, чтобы продолжить", color = OrpheusColors.TextSecondary, fontSize = 12.sp)
                                }
                                Icon(Icons.Default.PlayArrow, contentDescription = "Продолжить", tint = OrpheusColors.TextPrimary, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    if (downloadedState.stoppableCount > 0) {
                        item(key = "dl-stop-all") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 6.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(OrpheusColors.SurfaceRaised)
                                    .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(12.dp))
                                    .pressable(0.98f) { OfflineDownloader.stopAll() }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(app.myspoti.engine.R.string.downloads_stop_all_title), color = OrpheusColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    Text("Активных загрузок: ${downloadedState.stoppableCount}", color = OrpheusColors.TextSecondary, fontSize = 12.sp)
                                }
                                Icon(Icons.Default.Close, contentDescription = stringResource(app.myspoti.engine.R.string.downloads_stop_all_title), tint = OrpheusColors.TextPrimary, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    val nonOutageFailedRequests = activeOutageBatch?.let { batch ->
                        downloadedState.failedRequests.filterNot { it.trackId in batch.parkedTrackIds }
                    } ?: downloadedState.failedRequests
                    if (nonOutageFailedRequests.isNotEmpty()) {
                        item(key = "dl-failed-banner") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 6.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(OrpheusColors.AccentCoral.copy(alpha = 0.14f))
                                    .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                    .pressable(0.98f) {
                                        nonOutageFailedRequests.forEach { OfflineDownloader.retry(it.trackId) }
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Ошибок загрузки: ${nonOutageFailedRequests.size}", color = OrpheusColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Нажмите, чтобы повторить все", color = OrpheusColors.TextSecondary, fontSize = 12.sp)
                                }
                                Text("Повторить", color = OrpheusColors.AccentCoral, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    val flacAlert = flacSummary.visibleAlert
                    if (flacAlert != null) {
                        item(key = "dl-flac-alert") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 6.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(OrpheusColors.SurfaceRaised)
                                    .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(12.dp))
                                    .pressable(0.98f) { OfflineDownloader.checkFlacSources() }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(flacAlert.headline, color = OrpheusColors.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                    Text(flacAlert.detail, color = OrpheusColors.TextSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                Spacer(Modifier.width(8.dp))
                                Icon(Icons.Default.Close, contentDescription = "Скрыть", tint = OrpheusColors.TextSecondary, modifier = Modifier.size(18.dp).pressable(0.95f) { OfflineDownloader.dismissFlacAlert() })
                            }
                        }
                    }
                    if (pendingUpdates.isNotEmpty()) {
                        items(pendingUpdates, key = { "dl-upd:${it.uri}" }) { col ->
                            val p = col.pendingSnapshot ?: return@items
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 4.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(OrpheusColors.Surface)
                                    .pressable(0.98f) { OfflineCollections.retryPendingUpdate(context, col.uri) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(col.name.ifBlank { p.name }, color = OrpheusColors.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                                    Text("Обновление: ${p.status}", color = OrpheusColors.TextSecondary, fontSize = 12.sp)
                                }
                                Text("Повторить", color = OrpheusColors.AccentCoral, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                if (effectiveLoading) {
                    item(key = "loading") {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 40.dp),
                        ) {
                            CircularProgressIndicator(
                                color = OrpheusColors.AccentCoral,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                } else if (effectiveEmpty) {
                    item(key = "empty") {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 32.dp, vertical = 48.dp),
                        ) {
                            val hasFiltersOrQuery = !facets.isDefault || query.isNotBlank()
                            Text(
                                text = if (downloadedOnly && OfflineStore.tracks.isEmpty() && OfflineDownloader.requests.isEmpty()) {
                                    stringResource(app.myspoti.engine.R.string.downloads_empty_title)
                                } else if (hasFiltersOrQuery) {
                                    "Совпадений нет"
                                } else {
                                    "Медиатека пуста"
                                },
                                color = OrpheusColors.TextPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                            if (hasFiltersOrQuery) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "Попробуйте изменить фильтры или запрос.",
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 13.5.sp,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(16.dp))
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(38.dp)
                                        .clip(RoundedCornerShape(19.dp))
                                        .background(OrpheusColors.SurfaceRaised)
                                        .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(19.dp))
                                        .pressable(0.95f) {
                                            downloadedOnly = false
                                            serviceFilter = null
                                            kindFilter = null
                                            query = ""
                                        }
                                        .padding(horizontal = 20.dp),
                                ) {
                                    Text(
                                        text = "Очистить всё",
                                        color = OrpheusColors.TextPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    val activeOutageBatch = outageBatch
                if (activeOutageBatch != null && activeOutageBatch.count > 0) {
                    val liveStrictMode = runCatching {
                        com.music.spotui.data.preferences.getFlacFallbackMode(context) == com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT
                    }.getOrDefault(activeOutageBatch.strictMode)
                    item(key = "dl-flac-outage-batch") {
                        FlacOutageBatchBanner(
                            batch = activeOutageBatch,
                            strictMode = liveStrictMode,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        )
                    }
                }
                if (downloadedOnly) {
                        val waiting = downloadedState.activeRequests + downloadedState.failedRequests
                        items(waiting, key = { "dl-req:${it.trackId}" }) { req ->
                            val st = OfflineStore.status[req.trackId]
                            val problem = st == OfflineStatus.Failed || st == OfflineStatus.Unavailable
                            val reasonText = hubDownloadProblemText(req.trackId, st, paused)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { if (problem) OfflineDownloader.retry(req.trackId) }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                            ) {
                                GlideImage(
                                    model = app.myspoti.api.resolveYtmCoverUri(req.coverUrl, if (isYtmKey(req.trackId)) "ytmusic:track:${req.trackId.removePrefix(YTM_PREFIX)}" else "spotify:track:${req.trackId}")
                                        .ifBlank { spotifyImageUrl(req.coverUrl).orEmpty() },
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(OrpheusColors.Surface),
                                ) { it.diskCacheStrategy(DiskCacheStrategy.ALL) }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 12.dp),
                                ) {
                                    Text(
                                        text = req.title,
                                        color = OrpheusColors.TextPrimary.copy(alpha = 0.72f),
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = reasonText,
                                        color = if (problem) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                                        fontSize = 12.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                DownloadBadge(st, size = 18.dp)
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(app.myspoti.engine.R.string.download_cancel),
                                    tint = OrpheusColors.TextSecondary,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .pressable(0.95f) { OfflineDownloader.cancel(req.trackId) }
                                        .padding(4.dp),
                                )
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(app.myspoti.engine.R.string.content_description_context_menu),
                                    tint = OrpheusColors.TextSecondary,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .pressable(0.95f) { menuSong = hubRequestToSong(req) }
                                        .padding(4.dp),
                                )
                            }
                        }
                        items(downloadedState.tracks, key = { "dl-trk:${it.trackId}" }) { track ->
                            val trackUri = if (isYtmKey(track.trackId)) {
                                "ytmusic:track:${track.trackId.removePrefix(YTM_PREFIX)}"
                            } else {
                                "spotify:track:${track.trackId}"
                            }
                            val isCurrent = LocalPlayer.active.value && nowPlaying.uri == trackUri
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val idx = downloadedState.tracks.indexOf(track).coerceAtLeast(0)
                                        OfflineSwitchController.clearHybridState()
                                        LocalPlayer.play(
                                            downloadedState.tracks.map(OfflineStore::toLocalTrack),
                                            idx,
                                            context = "Скачанное",
                                        )
                                    }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                            ) {
                                GlideImage(
                                    model = OfflineStore.coverFile(track) ?: spotifyImageUrl(track.coverUrl),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(OrpheusColors.Surface),
                                ) { it.diskCacheStrategy(DiskCacheStrategy.ALL) }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 12.dp),
                                ) {
                                    Text(
                                        text = track.title,
                                        color = if (isCurrent) OrpheusColors.AccentCoral else OrpheusColors.TextPrimary,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        DownloadBadge(OfflineStatus.Done, size = 13.dp)
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = listOfNotNull(
                                                track.artist.takeIf { it.isNotBlank() },
                                                track.actualCodecLabel.takeIf { it.isNotBlank() },
                                            ).joinToString(" · "),
                                            color = OrpheusColors.TextSecondary,
                                            fontSize = 12.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(app.myspoti.engine.R.string.content_description_context_menu),
                                    tint = OrpheusColors.TextSecondary,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .pressable(0.95f) { menuSong = OfflineStore.toSong(track) }
                                        .padding(4.dp),
                                )
                            }
                        }
                    }
                    val collectionsToRender = if (downloadedOnly) downloadedState.collections else shown
                    items(collectionsToRender, key = { "${it.service}:${it.kind}:${it.uri}" }) { item ->
                        val pinnedLikedCount = if (item.isPinnedLiked) {
                            if (item.service == ServiceSource.SPOTIFY) homeState.spotifyLikedCount else homeState.ytmLikedCount
                        } else null
                        HubLibraryRow(item = item, likedCount = pinnedLikedCount) {
                            HubRecentOpenedStore.recordOpened(item.uri)
                            when {
                                item.isPinnedLiked && item.service == ServiceSource.SPOTIFY -> navController.navigate(Routes.Liked.route)
                                item.isPinnedLiked && item.service == ServiceSource.YTM -> navController.navigate(Routes.LikedYtm.route)
                                item.kind == HubLibraryKind.ARTIST && item.service == ServiceSource.YTM ->
                                    navController.navigate(artistRoute(item.name, "ytmusic:artist:${item.id}"))
                                item.kind == HubLibraryKind.ARTIST ->
                                    navController.navigate(artistRoute(item.name, item.id))
                                item.kind == HubLibraryKind.ALBUM && item.service == ServiceSource.YTM ->
                                    navController.navigate(albumRoute(item.name, item.artists, "ytmusic:album:${item.id}"))
                                item.kind == HubLibraryKind.ALBUM ->
                                    navController.navigate(albumRoute(item.name, item.artists, item.id))
                                item.service == ServiceSource.YTM -> navController.navigate(playlistRoute("ytmusic:playlist:${item.id}", item.name))
                                else -> navController.navigate(playlistRoute(item.id, item.name))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun hubRequestToSong(req: OfflineDownloader.Request): SongsModel {
    val isYtm = isYtmKey(req.trackId)
    val cleanYtm = if (isYtm) req.trackId.removePrefix(YTM_PREFIX) else ""
    val trackUrl = if (isYtm) "ytmusic:track:$cleanYtm" else "spotify:track:${req.trackId}"
    val resolvedCover = app.myspoti.api.resolveYtmCoverUri(req.coverUrl, trackUrl)
    return SongsModel(
        id = if (isYtm) req.trackId.hashCode() and 0x7fffffff else "track:${req.trackId}".hashCode() and 0x7fffffff,
        title = req.title,
        album = req.album,
        singer = req.artist,
        coverUri = resolvedCover,
        url = trackUrl,
        spotifyTrackId = if (isYtm) "" else req.trackId,
        durationMs = req.durationMs.toInt(),
        albumId = req.albumId,
    )
}

private fun hubDownloadProblemText(trackId: String, status: OfflineStatus?, paused: Boolean): String {
    val reasonLabel = when (OfflineStore.errorReasons[trackId]) {
        DownloadErrorReason.TIMEOUT -> "Таймаут загрузки"
        DownloadErrorReason.UNAVAILABLE, DownloadErrorReason.NOT_FOUND -> "Трек недоступен"
        DownloadErrorReason.MISMATCH, DownloadErrorReason.VERSION_MISMATCH -> "Несовпадение трека"
        DownloadErrorReason.WRITE_FAILED, DownloadErrorReason.DISK_ERROR -> "Ошибка записи на диск"
        DownloadErrorReason.DOWNLOAD_FORBIDDEN -> "Загрузка запрещена"
        DownloadErrorReason.SESSION_EXPIRED -> "Сессия истекла"
        DownloadErrorReason.DEVICE_REVOKED -> "Устройство отозвано"
        DownloadErrorReason.RATE_LIMITED -> "Лимит запросов"
        DownloadErrorReason.NETWORK_ERROR -> "Ошибка сети"
        DownloadErrorReason.SERVER_DOWN -> "Сервер временно недоступен"
        null -> when (OfflineStore.missReasons[trackId]) {
            FlacMissReason.NO_OFFER, FlacMissReason.NOT_FOUND -> "FLAC не найден"
            FlacMissReason.FILE_REJECTED, FlacMissReason.VERSION_MISMATCH -> "Файл отклонён"
            FlacMissReason.DOWNLOAD_FORBIDDEN -> "Загрузка запрещена"
            FlacMissReason.TIMEOUT -> "Таймаут сети"
            FlacMissReason.RATE_LIMITED -> "Лимит запросов"
            FlacMissReason.AUTH_REQUIRED, FlacMissReason.SESSION_EXPIRED -> "Нужен вход в источник"
            FlacMissReason.DEVICE_REVOKED -> "Устройство отозвано"
            FlacMissReason.SERVER_DOWN -> "Сервер временно недоступен"
            FlacMissReason.DISK_ERROR -> "Недостаточно места на диске"
            FlacMissReason.OFFLINE, FlacMissReason.NETWORK_ERROR -> "Нет сети"
            FlacMissReason.NONE, FlacMissReason.UNKNOWN, null -> null
        }
    }
    return when (status) {
        OfflineStatus.Unavailable -> listOfNotNull("Повторить", reasonLabel ?: "Недоступно").joinToString(" · ")
        OfflineStatus.Failed -> {
            val na = OfflineStore.notAnswering[trackId]?.let { "Не отвечает: $it" }
            listOfNotNull(na ?: reasonLabel ?: "Ошибка загрузки", "Повторить").joinToString(" · ")
        }
        else -> if (paused) "Приостановлено" else "Загрузка…"
    }
}

private val FACET_ACTIVE_BG = Color(0xFFFFCAD4)
private val FACET_ACTIVE_FG = Color(0xFF35121B)
private val FACET_INACTIVE_FG = Color(0xFFE4DEEE)
private val LIBRARY_DOWNLOADED_GREEN = Color(0xFF4ADE80)

/** Consolidated FLAC check outage banner shared by HubLibraryScreen and ContextScreen (playlists/albums). */
@Composable
internal fun FlacOutageBatchBanner(
    batch: com.music.spotui.data.offline.FlacOutageBatch,
    strictMode: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(OrpheusColors.SurfaceRaised)
            .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                batch.bannerMessage,
                color = OrpheusColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Icon(
                Icons.Default.Close,
                contentDescription = "Скрыть",
                tint = OrpheusColors.TextSecondary,
                modifier = Modifier
                    .size(18.dp)
                    .pressable(0.95f) { OfflineDownloader.dismissOutageBatch() },
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(top = 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(OrpheusColors.AccentCoral.copy(alpha = 0.18f))
                    .pressable(0.97f) { OfflineDownloader.retryOutageBatchLater() }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    "Повторить позже",
                    color = OrpheusColors.AccentCoral,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (!strictMode && batch.parkedTrackIds.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(OrpheusColors.Surface)
                        .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(8.dp))
                        .pressable(0.97f) { OfflineDownloader.downloadOutageBatchAsLossy() }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        "Скачать в AAC/Opus",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun HubSheetOptionRow(
    label: String,
    selected: Boolean,
    dotColor: Color? = null,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Text(
            text = label,
            color = if (selected) OrpheusColors.AccentCoral else OrpheusColors.TextPrimary,
            fontSize = 15.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(Icons.Default.Check, null, tint = OrpheusColors.AccentCoral, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun HubLibFacetPill(
    label: String,
    active: Boolean,
    showCheckWhenActive: Boolean,
    showDropdownArrow: Boolean,
    activeBg: Color = FACET_ACTIVE_BG,
    activeFg: Color = FACET_ACTIVE_FG,
    onClick: () -> Unit,
) {
    val bg = if (active) activeBg else OrpheusColors.Surface
    val fg = if (active) activeFg else FACET_INACTIVE_FG
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
    ) {
        if (active && showCheckWhenActive) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(15.dp),
            )
        }
        Text(
            text = label,
            color = fg,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
        if (showDropdownArrow) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

internal fun toCollectionCompositionInput(col: OfflineCollection): CollectionCompositionInput {
    val hasActivePending = col.pendingSnapshot != null &&
        col.pendingSnapshot.status != SnapshotUpdateStatus.REJECTED_EMPTY
    return CollectionCompositionInput(
        canonicalUri = canonicalLibraryCollectionUri(col.uri),
        trackIds = col.trackIds,
        isCompleteSnapshot = col.completeSnapshot && !hasActivePending,
        tracked = true,
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun HubLibraryRow(
    item: HubLibraryItem,
    likedCount: Int? = null,
    onClick: () -> Unit,
) {
    val dotColor = if (item.service == ServiceSource.SPOTIFY) OrpheusColors.SpotifyBrand else OrpheusColors.YouTubeMusicBrand
    val svcLabel = if (item.service == ServiceSource.SPOTIFY) "Spotify" else "YT Music"
    val isFullyDownloaded = item.isFullyDownloaded
    val subText = buildString {
        append(svcLabel)
        if (item.isPinnedLiked) {
            if (likedCount != null && likedCount > 0) {
                append(" · ")
                append(likedCount)
                append(" треков")
            }
        } else if (item.subtitle.isNotBlank()) {
            val parts = item.subtitle.removePrefix("Плейлист • ").removePrefix("Playlist • ")
                .split(" · ")
                .map { it.trim() }
                .filter { part ->
                    part.isNotBlank() &&
                        !part.equals(svcLabel, ignoreCase = true) &&
                        !part.equals("YouTube Music", ignoreCase = true) &&
                        !part.equals("Spotify", ignoreCase = true)
                }
            if (parts.isNotEmpty()) {
                append(" · ")
                append(parts.joinToString(" · "))
            }
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .pressable(0.98f, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 7.dp),
    ) {
        if (item.isPinnedLiked) {
            val bg = if (item.service == ServiceSource.SPOTIFY) Color(0xFF111B16) else Color(0xFF1D1318)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(bg),
            ) {
                Icon(Icons.Default.Favorite, null, tint = dotColor, modifier = Modifier.size(22.dp))
            }
        } else {
            val coverShape = if (item.kind == HubLibraryKind.ARTIST) CircleShape else RoundedCornerShape(10.dp)
            val coverUrl = remember(item.coverUri) {
                spotifyImageUrl(item.coverUri) ?: item.coverUri
            }
            val thumbPx = with(LocalDensity.current) { 52.dp.roundToPx() }
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(coverShape)
                    .background(OrpheusColors.SurfaceRaised),
            ) {
                if (coverUrl.isNotBlank()) {
                    GlideImage(
                        model = coverUrl,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = { builder ->
                            builder
                                .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                                .override(thumbPx)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                color = OrpheusColors.TextPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = subText,
                    color = OrpheusColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isFullyDownloaded) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(LIBRARY_DOWNLOADED_GREEN.copy(alpha = 0.15f)),
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Скачано",
                    tint = LIBRARY_DOWNLOADED_GREEN,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
        Text(
            text = "›",
            color = OrpheusColors.TextMuted,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private fun hubSortLabel(sort: HubLibrarySort): String = when (sort) {
    HubLibrarySort.RECENT -> "Недавние"
    HubLibrarySort.BY_SERVICE -> "По сервисам"
    HubLibrarySort.ALPHABETICAL -> "А–Я"
    HubLibrarySort.DOWNLOADED_FIRST -> "Сначала скачанные"
}
