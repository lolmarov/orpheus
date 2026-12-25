package com.music.spotui.ui.screens

import android.widget.Toast
import com.music.spotui.ui.navigation.navigateSingleTop
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapVert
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
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import com.music.spotui.data.local.PinPickerEngine
import com.music.spotui.data.local.PinPickerFilter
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
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.applyCoverCropSpec
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.resolveCoverCardUrl
import com.music.spotui.ui.components.resolveCoverTileUrl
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
import kotlinx.coroutines.withContext

/**
 * Screen 19: Orpheus Hub Library.
 * - 3 combinable facet pills: `Скачанное` · `Сервис ⌄` · `Тип ⌄`
 * - Pinned duo on top: `Любимые Spotify` + `Любимые YT Music`
 * - No local playlists
 * - 4-mode sort (`Недавние ⌄` by `lastOpenedAt` + interleaved unopened items, `По сервисам`,
 *   `А–Я`, `Сначала скачанные`), while service-only filter keeps native service order.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
fun HubLibraryScreen(
    navController: NavController,
    externalListState: LazyListState? = null,
    accountStatusOverride: com.music.spotui.data.repository.AccountStatus? = null,
    stateOverride: com.music.spotui.data.repository.HubLibraryState? = null,
    autoRefresh: Boolean = true,
    onSaveScroll: ((Int, Int) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repoAccount by AccountRepository.status.collectAsState()
    val account = accountStatusOverride ?: repoAccount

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
    var pinsSheetOpen by remember { mutableStateOf(false) }
    var actionItem by remember { mutableStateOf<HubLibraryItem?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var combinedMixLoading by remember { mutableStateOf(false) }
    val combinedMixSeed = rememberSaveable { (System.currentTimeMillis() / 60_000L) xor 0x5A17L }
    val accountKey = buildLibraryIdentityKey(account)

    remember(context, stateOverride) {
        if (stateOverride == null) {
            HubRecentOpenedStore.init(context)
            HubLibraryStore.init(context)
        }
        true
    }
    // Synchronously seed from the process-scoped store on frame 1 (zero "Найдено 2" flash on re-entry).
    val initialSnapshot = remember(accountKey, stateOverride) {
        stateOverride ?: HubLibraryStore.activateAccount(accountKey, account)
    }
    val storeState by HubLibraryStore.state.collectAsState()
    val activeState = stateOverride ?: if (storeState.accountKey == accountKey) storeState else initialSnapshot
    val rawItems = activeState.items
    val offlineSummaries = activeState.offlineSummaries
    val loading = activeState.loading
    val isGrid = activeState.isGrid
    val pinnedUris = activeState.pinnedUris
    val sort = activeState.sort
    val internalListState = rememberSaveable(accountKey, saver = LazyListState.Saver) {
        LazyListState(initialSnapshot.scrollIndex, initialSnapshot.scrollOffset)
    }
    val listState = externalListState ?: internalListState

    val storeVersion = HubRecentOpenedStore.version

    DisposableEffect(accountKey, listState, stateOverride) {
        onDispose {
            val idx = listState.firstVisibleItemIndex
            val off = listState.firstVisibleItemScrollOffset
            onSaveScroll?.invoke(idx, off)
            if (stateOverride == null) {
                HubLibraryStore.saveScrollPosition(
                    accountKey = accountKey,
                    index = idx,
                    offset = off,
                )
            }
        }
    }

    LaunchedEffect(listState) {
        TabReselect.library.collect {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }

    LaunchedEffect(accountKey, autoRefresh, stateOverride) {
        if (!autoRefresh || stateOverride != null) return@LaunchedEffect
        snapshotFlow {
            val tracked = OfflineCollections.collections.values.toList()
            val tracksSnapshot = OfflineStore.tracks.values.toList()
            tracked to tracksSnapshot
        }
            .map { (tracked, tracksSnapshot) ->
                val readableIds = tracksSnapshot
                    .asSequence()
                    .filter { OfflineStore.isFileReadable(it) }
                    .map { it.trackId }
                    .toSet()
                HubLibraryStore.updateOfflineInputs(
                    accountKey = accountKey,
                    trackedCollections = tracked.map(::toCollectionCompositionInput),
                    downloadedTrackIds = readableIds,
                )
            }
            .flowOn(Dispatchers.Default)
            .collect()
    }

    LaunchedEffect(accountKey, autoRefresh, stateOverride) {
        if (!autoRefresh || stateOverride != null) return@LaunchedEffect
        HubRecentOpenedStore.init(context)
        HubLibraryStore.init(context)
        ProfileCache.ensure(context)
        HubLibraryStore.refresh(accountKey, account, force = false)
    }

    val preparedItems by remember(rawItems, offlineSummaries, storeVersion) {
        derivedStateOf {
            rawItems.map { item ->
                val openedAt = HubRecentOpenedStore.lastOpenedAt(item.uri)
                val snap = offlineSummaries[canonicalLibraryCollectionUri(item.uri)]
                val withOpened = if (openedAt == item.lastOpenedAt) item else item.copy(lastOpenedAt = openedAt)
                if (withOpened.isSystemDownloads) {
                    val liveDlCount = OfflineStore.tracks.values.distinctBy { it.file.ifBlank { it.trackId } }.size
                    withOpened.copy(
                        isDownloaded = liveDlCount > 0,
                        downloadedCount = liveDlCount,
                        totalCount = liveDlCount,
                        offlineSnapshot = null,
                    )
                } else if (snap != null) {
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
    val tracksVersion = OfflineStore.tracksVersion
    val readableTracks by produceState(
        initialValue = emptyList<OfflineTrack>(),
        key1 = tracksVersion,
        key2 = accountKey,
    ) {
        val snapshot = OfflineStore.tracks.values.toList()
        value = withContext(Dispatchers.IO) {
            snapshot.filter { OfflineStore.isFileReadable(it) }
        }
    }
    val downloadedState by remember(accountKey, preparedItems, readableTracks, facets, sort, query) {
        derivedStateOf {
            val _statusVer = OfflineStore.statusVersion
            HubDownloadedFilterEngine.compute(
                accountKey = accountKey,
                collections = preparedItems,
                tracks = readableTracks,
                requests = OfflineDownloader.requests.values.toList(),
                statuses = OfflineStore.status.toMap(),
                facets = facets,
                sort = sort,
                query = query,
            )
        }
    }
    fun openLibraryItem(item: HubLibraryItem) {
        HubRecentOpenedStore.recordOpened(item.uri)
        when {
            item.isSystemDownloads -> navController.navigateSingleTop(Routes.Downloads.route)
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
                        HubLibraryStore.setSort(accountKey, option)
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

    if (pinsSheetOpen) {
        var pinsQuery by remember { mutableStateOf("") }
        var pinsFilter by remember { mutableStateOf(PinPickerFilter.ALL) }
        val pinsFocus = remember { FocusRequester() }
        val pinPicker = remember(preparedItems, pinnedUris, pinsFilter, pinsQuery) {
            PinPickerEngine.filter(
                items = preparedItems,
                pinnedUris = pinnedUris,
                filter = pinsFilter,
                query = pinsQuery,
            )
        }
        LookSheet(
            onDismissRequest = { pinsSheetOpen = false },
            containerColor = OrpheusColors.Surface,
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "Закреплённые подборки",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(OrpheusColors.Background)
                        .padding(horizontal = 12.dp),
                ) {
                    Icon(Icons.Default.Search, null, tint = OrpheusColors.TextSecondary, modifier = Modifier.size(18.dp))
                    BasicTextField(
                        value = pinsQuery,
                        onValueChange = { pinsQuery = it },
                        singleLine = true,
                        cursorBrush = SolidColor(OrpheusColors.AccentCoral),
                        textStyle = TextStyle(color = OrpheusColors.TextPrimary, fontSize = 14.sp),
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                            .focusRequester(pinsFocus),
                        decorationBox = { inner ->
                            if (pinsQuery.isEmpty()) {
                                Text(
                                    text = "Название или исполнитель",
                                    color = OrpheusColors.TextMuted,
                                    fontSize = 14.sp,
                                )
                            }
                            inner()
                        },
                    )
                    if (pinsQuery.isNotEmpty()) {
                        SearchClearButton(pinsFocus, OrpheusColors.TextSecondary) { pinsQuery = "" }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                ) {
                    listOf(
                        PinPickerFilter.ALL to "Все",
                        PinPickerFilter.PLAYLISTS to "Плейлисты",
                        PinPickerFilter.ALBUMS to "Альбомы",
                        PinPickerFilter.ARTISTS to "Артисты",
                    ).forEach { (candidateFilter, label) ->
                        val active = pinsFilter == candidateFilter
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (active) FACET_ACTIVE_BG else OrpheusColors.Background)
                                .clickable { pinsFilter = candidateFilter }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = label,
                                color = if (active) FACET_ACTIVE_FG else OrpheusColors.TextSecondary,
                                fontSize = 12.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (pinPicker.hasQueryOrFilter) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 2.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .clickable {
                                    pinsQuery = ""
                                    pinsFilter = PinPickerFilter.ALL
                                },
                        ) {
                            Text(
                                text = "Сбросить",
                                color = OrpheusColors.AccentCoral,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "Найдено ${pinPicker.all.size}",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.5.sp,
                        )
                    }
                }
                if (pinPicker.isEmpty) {
                    Text(
                        text = when {
                            pinsQuery.isNotBlank() -> "Ничего не найдено по запросу «${pinsQuery.trim()}»"
                            pinsFilter != PinPickerFilter.ALL -> "В этом разделе нечего закрепить"
                            else -> "Пока нет подборок для закрепления"
                        },
                        color = OrpheusColors.TextSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                } else {
                    // Space reserved for the list keeps the sheet usable above the keyboard.
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 360.dp),
                    ) {
                        items(pinPicker.all, key = { "pin-opt:${it.service}:${it.kind}:${it.uri}" }) { candidate ->
                            val canonical = canonicalLibraryCollectionUri(candidate.uri)
                            val isPinned = canonical in pinnedUris
                            val svcName = if (candidate.service == ServiceSource.SPOTIFY) "Spotify" else "YouTube Music"
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { HubLibraryStore.togglePin(accountKey, candidate.uri) }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                            ) {
                                ServiceInlineIcon(service = candidate.service, size = 16.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = candidate.name,
                                        color = if (isPinned) OrpheusColors.AccentCoral else OrpheusColors.TextPrimary,
                                        fontSize = 14.5.sp,
                                        fontWeight = if (isPinned) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = svcName,
                                        color = OrpheusColors.TextSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                    )
                                }
                                if (isPinned) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Закреплено",
                                        tint = OrpheusColors.AccentCoral,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    actionItem?.let { target ->
        val isPinned = canonicalLibraryCollectionUri(target.uri) in pinnedUris
        LookSheet(
            onDismissRequest = { actionItem = null },
            containerColor = OrpheusColors.Surface,
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    ServiceInlineIcon(service = target.service, size = 16.dp)
                    Text(
                        text = target.name,
                        color = OrpheusColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                HubSheetOptionRow(
                    label = if (isPinned) "Открепить" else "Закрепить",
                    selected = isPinned,
                ) {
                    HubLibraryStore.togglePin(accountKey, target.uri)
                    actionItem = null
                }
                HubSheetOptionRow(
                    label = "Открыть",
                    selected = false,
                ) {
                    actionItem = null
                    openLibraryItem(target)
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
        // Header: "Медиатека" + Search + Settings + Avatar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
        ) {
            Text(
                text = "Медиатека",
                color = OrpheusColors.TextPrimary,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .pressable(0.92f) {
                        searchOpen = !searchOpen
                        if (!searchOpen) query = ""
                    }
                    .semantics {
                        role = Role.Button
                        contentDescription = "Поиск в медиатеке"
                    },
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = if (searchOpen) OrpheusColors.AccentCoral else OrpheusColors.TextPrimary,
                    modifier = Modifier.size(21.dp),
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .pressable(0.92f) { navController.navigate(Routes.Settings.route) }
                    .semantics {
                        role = Role.Button
                        contentDescription = "Настройки"
                    },
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = null,
                    tint = OrpheusColors.TextPrimary,
                    modifier = Modifier.size(21.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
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
                showDownloadIconWhenInactive = true,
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

        // Reset & Count summary row (only shown when filtering or searching)
        if (!facets.isDefault || query.isNotBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 2.dp),
            ) {
                if (!facets.isDefault) {
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .pressable(0.95f) {
                                downloadedOnly = false
                                serviceFilter = null
                                kindFilter = null
                            }
                            .padding(end = 12.dp),
                    ) {
                        Text(
                            text = "Сбросить",
                            color = OrpheusColors.AccentCoral,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (!loading || activeState.hasCatalogData || downloadedOnly) {
                    val resultCount = if (downloadedOnly) {
                        downloadedState.collections.size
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
        // A completed read of this same account/snapshot carries the real available liked songs.
        val ytmLibraryState = (stateOverride ?: storeState).takeIf { it.accountKey == accountKey }
        val ytmLikedDisplayCount = ytmLibraryState?.ytmLikedAvailableCount ?: homeState.ytmLikedCount
        val ytmLikedDisplayLabel = ytmLibraryState?.ytmLikedCountLabel(fallbackDeclared = homeState.ytmLikedCount)
        val paused by OfflineDownloader.pausedState
        val flacSummary by OfflineDownloader.flacSummary
        val outageBatch by OfflineDownloader.outageBatch.collectAsState()
        val nowPlaying by SongPlayer.nowPlaying
        val pendingUpdates by remember {
            derivedStateOf { OfflineCollections.collections.values.filter { it.pendingSnapshot != null } }
        }
        val effectiveLoading = if (downloadedOnly) (loading && downloadedState.showEmptyState) else (loading && shown.isEmpty())
        val effectiveEmpty = if (downloadedOnly) downloadedState.showEmptyState else shown.isEmpty()
        val allVisibleCollections = if (downloadedOnly) downloadedState.collections else shown
        val pinnedItems = remember(allVisibleCollections, pinnedUris) {
            allVisibleCollections.filter { canonicalLibraryCollectionUri(it.uri) in pinnedUris }
        }
        val restItems = remember(allVisibleCollections, pinnedUris) {
            allVisibleCollections.filterNot { canonicalLibraryCollectionUri(it.uri) in pinnedUris }
        }
        if (stateOverride == null && !downloadedOnly && !effectiveLoading) {
            WarmLibraryCovers(accountKey, restItems, isGrid, listState)
        }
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
                contentPadding = PaddingValues(top = 4.dp, bottom = bottomBarsSpace() + 16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (pinnedItems.isNotEmpty() && !effectiveLoading) {
                    item(key = "pinned-hdr") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
                        ) {
                            Text(
                                text = "Закреплено",
                                color = OrpheusColors.TextPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.3).sp,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
                                modifier = Modifier
                                    .widthIn(min = 48.dp)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { pinsSheetOpen = true }
                                    .padding(horizontal = 8.dp)
                                    .semantics {
                                        role = Role.Button
                                        contentDescription = "Настроить закреплённые подборки"
                                    },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PushPin,
                                    contentDescription = null,
                                    tint = OrpheusColors.TextSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "›",
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    items(pinnedItems.chunked(3), key = { row -> "pinned-row:${row.joinToString("|") { it.uri }}" }) { rowItems ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 5.dp),
                        ) {
                            rowItems.forEach { item ->
                                val pinnedLikedCount = if (item.isPinnedLiked) {
                                    if (item.service == ServiceSource.SPOTIFY) homeState.spotifyLikedCount else ytmLikedDisplayCount
                                } else null
                                HubLibraryPinnedCard(
                                    item = item,
                                    likedCount = pinnedLikedCount,
                                    likedCountLabel = if (item.isPinnedLiked && item.service != ServiceSource.SPOTIFY) ytmLikedDisplayLabel else null,
                                    onClick = { openLibraryItem(item) },
                                    onLongClick = { actionItem = item },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(3 - rowItems.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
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
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            testTag = "library_liked_mix_card",
                        )
                    }
                }
                item(key = "sort-view-bar") {
                    val isServiceNative = facets.preservesServiceNativeOrder
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .then(if (isServiceNative) Modifier else Modifier.pressable(0.96f) { sortSheetOpen = true })
                                .padding(horizontal = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.SwapVert,
                                contentDescription = null,
                                tint = if (isServiceNative) OrpheusColors.TextSecondary else OrpheusColors.TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (isServiceNative) "Порядок сервиса" else hubSortLabel(sort),
                                color = if (isServiceNative) OrpheusColors.TextSecondary else OrpheusColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (!isServiceNative) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = OrpheusColors.TextSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .pressable(0.92f) { HubLibraryStore.setGridMode(accountKey, !isGrid) }
                                .semantics {
                                    role = Role.Button
                                    contentDescription = if (isGrid) "Показать списком" else "Показать сеткой"
                                },
                        ) {
                            Icon(
                                imageVector = if (isGrid) Icons.AutoMirrored.Outlined.FormatListBulleted else Icons.Outlined.GridView,
                                contentDescription = null,
                                tint = OrpheusColors.TextPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                val activeOutageBatch = outageBatch
                if (!downloadedOnly && !effectiveLoading && (activeState.spotifyFailed || activeState.ytmFailed)) {
                    val failedLabel = when {
                        activeState.spotifyFailed && activeState.ytmFailed -> "Spotify и YT Music"
                        activeState.spotifyFailed -> "Spotify"
                        else -> "YT Music"
                    }
                    item(key = "lib-catalog-error") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(OrpheusColors.SurfaceRaised)
                                .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(12.dp))
                                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Не удалось обновить $failedLabel",
                                    color = OrpheusColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Показаны сохранённые подборки",
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        scope.launch {
                                            refreshing = true
                                            try {
                                                HubLibraryStore.refresh(accountKey, account, force = true)
                                            } finally {
                                                refreshing = false
                                            }
                                        }
                                    }
                                    .padding(horizontal = 12.dp),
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
                    if (isGrid) {
                        items(restItems.chunked(2), key = { pair -> "grid-row:${pair.joinToString("|") { "${it.service}:${it.kind}:${it.uri}" }}" }) { pair ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 7.dp),
                            ) {
                                pair.forEach { item ->
                                    val likedCnt = if (item.isPinnedLiked) {
                                        if (item.service == ServiceSource.SPOTIFY) homeState.spotifyLikedCount else ytmLikedDisplayCount
                                    } else null
                                    HubLibraryGridCard(
                                        item = item,
                                        likedCount = likedCnt,
                                        likedCountLabel = if (item.isPinnedLiked && item.service != ServiceSource.SPOTIFY) ytmLikedDisplayLabel else null,
                                        onClick = { openLibraryItem(item) },
                                        onMoreClick = { actionItem = item },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    } else {
                        items(restItems, key = { "${it.service}:${it.kind}:${it.uri}" }) { item ->
                            val pinnedLikedCount = if (item.isPinnedLiked) {
                                if (item.service == ServiceSource.SPOTIFY) homeState.spotifyLikedCount else ytmLikedDisplayCount
                            } else null
                            HubLibraryRow(
                                item = item,
                                likedCount = pinnedLikedCount,
                                likedCountLabel = if (item.isPinnedLiked && item.service != ServiceSource.SPOTIFY) ytmLikedDisplayLabel else null,
                                onClick = { openLibraryItem(item) },
                                onMoreClick = { actionItem = item },
                            )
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
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x9E0C0B12))
            .border(1.dp, Color(0x29FFFFFF), RoundedCornerShape(14.dp))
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
    showDownloadIconWhenInactive: Boolean = false,
    activeBg: Color = FACET_ACTIVE_BG,
    activeFg: Color = FACET_ACTIVE_FG,
    onClick: () -> Unit,
) {
    val bg = if (active) activeBg else OrpheusColors.Surface
    val fg = if (active) activeFg else FACET_INACTIVE_FG
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 6.dp),
    ) {
        if (active && showCheckWhenActive) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(15.dp),
            )
        } else if (!active && showDownloadIconWhenInactive) {
            Icon(
                imageVector = Icons.Outlined.Download,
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

@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
private fun HubLibraryPinnedCard(
    item: HubLibraryItem,
    likedCount: Int? = null,
    likedCountLabel: String? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val svcLabel = if (item.service == ServiceSource.SPOTIFY) "Spotify" else "YouTube Music"
    val coverShape = if (item.kind == HubLibraryKind.ARTIST) CircleShape else RoundedCornerShape(12.dp)
    val thumbPx = with(LocalDensity.current) { 120.dp.roundToPx() }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(coverShape)
                .background(
                    if (item.isPinnedLiked) {
                        if (item.service == ServiceSource.SPOTIFY) {
                            Brush.linearGradient(listOf(Color(0xFF36B47A), Color(0xFF123630)))
                        } else {
                            Brush.linearGradient(listOf(Color(0xFFF65C85), Color(0xFF551727)))
                        }
                    } else if (item.isSystemDownloads) {
                        Brush.linearGradient(listOf(Color(0xFF3A4E7A), Color(0xFF141824)))
                    } else {
                        SolidColor(OrpheusColors.SurfaceRaised)
                    },
                ),
        ) {
            if (item.isPinnedLiked) {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxSize(0.4f),
                )
            } else if (item.isSystemDownloads) {
                Icon(
                    imageVector = Icons.Default.ArrowDownward,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxSize(0.4f),
                )
            } else {
                val coverUrl = remember(item.coverUri, item.uri) {
                    resolveCoverCardUrl(item.coverUri, item.uri)
                }
                if (coverUrl.isNotBlank()) {
                    GlideImage(
                        model = coverUrl,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = { builder ->
                            builder.applyCoverCropSpec(thumbPx)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (item.isFullyDownloaded) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color(0xCC0B0B11)),
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Скачано",
                        tint = LIBRARY_DOWNLOADED_GREEN,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = item.name,
            color = OrpheusColors.TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!item.isSystemDownloads) {
                ServiceInlineIcon(service = item.service, size = 12.dp)
            }
            Text(
                text = if (item.isSystemDownloads) {
                    if (item.downloadedCount > 0) "${item.downloadedCount} тр." else "На устройстве"
                } else if (item.isPinnedLiked && !likedCountLabel.isNullOrBlank() && likedCountLabel.contains("/")) {
                    "$likedCountLabel тр."
                } else if (item.isPinnedLiked && likedCount != null && likedCount > 0) {
                    "$likedCount тр."
                } else {
                    svcLabel
                },
                color = OrpheusColors.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
private fun HubLibraryGridCard(
    item: HubLibraryItem,
    likedCount: Int? = null,
    likedCountLabel: String? = null,
    onClick: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val svcLabel = if (item.service == ServiceSource.SPOTIFY) "Spotify" else "YouTube Music"
    val kindLabel = when (item.kind) {
        HubLibraryKind.PLAYLIST -> "Плейлист"
        HubLibraryKind.ALBUM -> "Альбом"
        HubLibraryKind.ARTIST -> "Исполнитель"
    }
    val subText = if (item.isSystemDownloads) {
        if (item.downloadedCount > 0) "На устройстве · ${item.downloadedCount} тр." else "На устройстве"
    } else if (item.isPinnedLiked && !likedCountLabel.isNullOrBlank() && likedCountLabel.contains("/")) {
        "$svcLabel · $likedCountLabel тр."
    } else if (item.isPinnedLiked && likedCount != null && likedCount > 0) {
        "$svcLabel · $likedCount тр."
    } else {
        "$svcLabel · $kindLabel"
    }
    val coverShape = if (item.kind == HubLibraryKind.ARTIST) CircleShape else RoundedCornerShape(14.dp)
    val thumbPx = with(LocalDensity.current) { 180.dp.roundToPx() }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onMoreClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(coverShape)
                .background(
                    if (item.isPinnedLiked) {
                        if (item.service == ServiceSource.SPOTIFY) {
                            Brush.linearGradient(listOf(Color(0xFF36B47A), Color(0xFF123630)))
                        } else {
                            Brush.linearGradient(listOf(Color(0xFFF65C85), Color(0xFF551727)))
                        }
                    } else if (item.isSystemDownloads) {
                        Brush.linearGradient(listOf(Color(0xFF3A4E7A), Color(0xFF141824)))
                    } else {
                        SolidColor(OrpheusColors.SurfaceRaised)
                    },
                ),
        ) {
            if (item.isPinnedLiked) {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxSize(0.36f),
                )
            } else if (item.isSystemDownloads) {
                Icon(
                    imageVector = Icons.Default.ArrowDownward,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxSize(0.36f),
                )
            } else {
                val coverUrl = remember(item.coverUri, item.uri) {
                    resolveCoverCardUrl(item.coverUri, item.uri)
                }
                if (coverUrl.isNotBlank()) {
                    GlideImage(
                        model = coverUrl,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = { builder ->
                            builder.applyCoverCropSpec(thumbPx)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0x99090810))
                    .clickable(onClick = onMoreClick)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Действия для ${item.name}"
                    },
            ) {
                Icon(
                    imageVector = Icons.Default.MoreHoriz,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (item.isFullyDownloaded) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color(0xCC0B0B11)),
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Скачано",
                        tint = LIBRARY_DOWNLOADED_GREEN,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = item.name,
            color = OrpheusColors.TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            ServiceInlineIcon(service = item.service, size = 13.dp)
            Text(
                text = subText,
                color = OrpheusColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun HubLibraryRow(
    item: HubLibraryItem,
    likedCount: Int? = null,
    likedCountLabel: String? = null,
    onMoreClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val svcLabel = if (item.service == ServiceSource.SPOTIFY) "Spotify" else "YT Music"
    val kindLabel = when (item.kind) {
        HubLibraryKind.PLAYLIST -> "Плейлист"
        HubLibraryKind.ALBUM -> "Альбом"
        HubLibraryKind.ARTIST -> "Исполнитель"
    }
    val isFullyDownloaded = item.isFullyDownloaded
    val subText = if (item.isSystemDownloads) {
        if (item.downloadedCount > 0) "На устройстве · ${item.downloadedCount} треков" else "На устройстве"
    } else buildString {
        append(svcLabel)
        if (item.isPinnedLiked) {
            if (!likedCountLabel.isNullOrBlank() && likedCountLabel.contains("/")) {
                append(" · ")
                append(likedCountLabel)
                append(" треков")
            } else if (likedCount != null && likedCount > 0) {
                append(" · ")
                append(likedCount)
                append(" треков")
            }
        } else if (item.subtitle.isNotBlank()) {
            val cleanedParts = item.subtitle
                .removePrefix("Плейлист • ")
                .removePrefix("Playlist • ")
                .split(" · ")
                .map { it.trim() }
                .filter { part ->
                    part.isNotBlank() &&
                        !part.equals(svcLabel, ignoreCase = true) &&
                        !part.equals("YouTube Music", ignoreCase = true) &&
                        !part.equals("Spotify", ignoreCase = true)
                }
            if (cleanedParts.isNotEmpty()) {
                append(" · ")
                append(cleanedParts.joinToString(" · "))
            }
        } else {
            append(" · ")
            append(kindLabel)
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onMoreClick,
            )
            .padding(start = 20.dp, end = if (onMoreClick != null) 8.dp else 20.dp, top = 7.dp, bottom = 7.dp),
    ) {
        if (item.isPinnedLiked || item.isSystemDownloads) {
            val brush = when {
                item.isSystemDownloads -> Brush.linearGradient(listOf(Color(0xFF3A4E7A), Color(0xFF141824)))
                item.service == ServiceSource.SPOTIFY -> Brush.linearGradient(listOf(Color(0xFF36B47A), Color(0xFF123630)))
                else -> Brush.linearGradient(listOf(Color(0xFFF65C85), Color(0xFF551727)))
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(brush),
            ) {
                Icon(
                    if (item.isSystemDownloads) Icons.Default.ArrowDownward else Icons.Default.Favorite,
                    null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        } else {
            val coverShape = if (item.kind == HubLibraryKind.ARTIST) CircleShape else RoundedCornerShape(10.dp)
            val coverUrl = remember(item.coverUri, item.uri) {
                resolveCoverTileUrl(item.coverUri, item.uri)
            }
            val thumbPx = with(LocalDensity.current) { 54.dp.roundToPx() }
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(coverShape)
                    .background(OrpheusColors.SurfaceRaised),
            ) {
                if (coverUrl.isNotBlank()) {
                    GlideImage(
                        model = coverUrl,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = { builder ->
                            builder.applyCoverCropSpec(thumbPx)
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
            Spacer(Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                ServiceInlineIcon(service = item.service, size = 14.dp)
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
        if (onMoreClick != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onMoreClick)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Действия для ${item.name}"
                    },
            ) {
                Icon(
                    imageVector = Icons.Default.MoreHoriz,
                    contentDescription = null,
                    tint = OrpheusColors.TextMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        } else {
            Text(
                text = "›",
                color = OrpheusColors.TextMuted,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private fun hubSortLabel(sort: HubLibrarySort): String = when (sort) {
    HubLibrarySort.RECENT -> "Недавние"
    HubLibrarySort.BY_SERVICE -> "По сервисам"
    HubLibrarySort.ALPHABETICAL -> "А–Я"
    HubLibrarySort.DOWNLOADED_FIRST -> "Сначала скачанные"
}
