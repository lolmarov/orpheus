package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.MediaKind
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.SearchHistoryPrefs
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.CrossServiceSearchBridge
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualExploreState
import com.music.spotui.data.repository.DualHomeMerge
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualSearchResult
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSearchBucket
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.OrpheusHeader
import com.music.spotui.ui.components.SEARCH_ROW_COVER_SIZE
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.SkeletonList
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.applyCoverCropSpec
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.launchVoiceSearch
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.resolveCoverTileUrl
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.OrpheusColors

enum class HubSearchFilter(val label: String) {
    ALL("Всё"),
    TRACKS("Треки"),
    VIDEOS("Видео / клипы"),
    PLAYLISTS("Плейлисты"),
    ARTISTS("Артисты");

    fun toYtmFilter(): app.myspoti.ytmusic.YtmSearchFilter = when (this) {
        ALL -> app.myspoti.ytmusic.YtmSearchFilter.ALL
        TRACKS -> app.myspoti.ytmusic.YtmSearchFilter.SONGS
        VIDEOS -> app.myspoti.ytmusic.YtmSearchFilter.VIDEOS
        PLAYLISTS -> app.myspoti.ytmusic.YtmSearchFilter.PLAYLISTS
        ARTISTS -> app.myspoti.ytmusic.YtmSearchFilter.ARTISTS
    }
}

data class SearchTrendItem(
    val label: String,
    val query: String,
    val subtitle: String = "",
)

data class SearchDiscovery(
    val trending: List<SearchTrendItem> = emptyList(),
    val categories: List<SearchTrendItem> = emptyList(),
)

/**
 * Pure JVM-testable builder deriving empty-search trending queries and genre categories
 * from live loaded [DualExploreState] charts, releases, and mood/genre tiles.
 */
object SearchTrendsBuilder {
    fun build(explore: DualExploreState, ytmOnly: Boolean): SearchDiscovery {
        val chartTracks = if (ytmOnly) {
            explore.ytmCharts
        } else {
            val sp = explore.spotifyCharts
            val yt = explore.ytmCharts
            buildList(sp.size + yt.size) {
                val max = maxOf(sp.size, yt.size)
                for (i in 0 until max) {
                    if (i < yt.size) add(yt[i])
                    if (i < sp.size) add(sp[i])
                }
            }
        }
        val fromCharts = chartTracks.map { ct ->
            val q = listOf(ct.track.title, ct.track.artist)
                .filter { it.isNotBlank() }
                .joinToString(" ")
            SearchTrendItem(
                label = ct.track.title,
                query = q.ifBlank { ct.track.title },
                subtitle = ct.track.artist,
            )
        }
        val fromReleases = if (fromCharts.isEmpty()) {
            explore.newReleases
                .filter { !ytmOnly || it.service == ServiceSource.YTM }
                .map { card ->
                    val q = listOf(card.title, card.artist)
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                    SearchTrendItem(
                        label = card.title,
                        query = q.ifBlank { card.title },
                        subtitle = card.artist,
                    )
                }
        } else {
            emptyList()
        }
        val trending = (fromCharts + fromReleases)
            .filter { it.label.isNotBlank() && it.query.isNotBlank() }
            .distinctBy { it.label.lowercase() }
            .take(6)

        val defaultMoodTitles = DualHomeMerge.defaultMoods().mapTo(HashSet()) { it.title.lowercase() }
        val loadedYtmMoods = explore.moods.filter { it.title.lowercase() !in defaultMoodTitles }
        val fallbackMoods = explore.moods.filter { it.title.lowercase() in defaultMoodTitles }
        val rawCategories = explore.ytmNavButtons + loadedYtmMoods + fallbackMoods
        val categories = rawCategories
            .filter { it.title.isNotBlank() }
            .distinctBy { it.title.trim().lowercase() }
            .take(8)
            .map { m ->
                SearchTrendItem(
                    label = m.title.trim(),
                    query = m.title.trim(),
                )
            }

        return SearchDiscovery(trending = trending, categories = categories)
    }
}

/**
 * Screen 03: Orpheus Hub Grouped Search.
 * Filter chips (`Всё`, `Треки`, `Видео / клипы`, `Плейлисты`, `Артисты`) and two clear sections
 * (**Spotify** and **YouTube Music**) with clean `48×48 dp` covers without corner badges.
 */
@Composable
fun HubSearchScreen(
    navController: NavController,
    searchViewModel: com.music.spotui.ui.viewmodel.SearchViewModel,
    accountStatusOverride: com.music.spotui.data.repository.AccountStatus? = null,
    spotifyReadyOverride: Boolean? = null,
    autoLoadExplore: Boolean = true,
    onKeyboardDismissed: (() -> Unit)? = null,
) {
    GroupedDualSearchScreen(
        navController = navController,
        searchViewModel = searchViewModel,
        ytmOnlyNative = false,
        accountStatusOverride = accountStatusOverride,
        spotifyReadyOverride = spotifyReadyOverride,
        autoLoadExplore = autoLoadExplore,
        onKeyboardDismissed = onKeyboardDismissed,
    )
}

/**
 * Native `#030303` YouTube Music search screen used when `AppMode.YTM` is active.
 */
@Composable
fun YtmSearchScreen(
    navController: NavController,
    searchViewModel: com.music.spotui.ui.viewmodel.SearchViewModel,
) {
    GroupedDualSearchScreen(
        navController = navController,
        searchViewModel = searchViewModel,
        ytmOnlyNative = true,
    )
}

@Composable
private fun GroupedDualSearchScreen(
    navController: NavController,
    searchViewModel: com.music.spotui.ui.viewmodel.SearchViewModel,
    ytmOnlyNative: Boolean,
    accountStatusOverride: com.music.spotui.data.repository.AccountStatus? = null,
    spotifyReadyOverride: Boolean? = null,
    autoLoadExplore: Boolean = true,
    onKeyboardDismissed: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val dual by searchViewModel.dualResults.collectAsState()
    val loading by searchViewModel.dualLoading.collectAsState()
    val failed by searchViewModel.dualError.collectAsState()
    val suggestions by searchViewModel.dualSuggestions.collectAsState()
    val recentQueries by SearchHistoryPrefs.queries.collectAsState()
    val exploreState by DualHomeRepository.exploreState.collectAsState()
    val repoAccount by AccountRepository.status.collectAsState()
    val account = accountStatusOverride ?: repoAccount
    val dummySpotifyReadyFlow = remember { kotlinx.coroutines.flow.MutableStateFlow(false) }
    val spotifyReadyFlow = remember(spotifyReadyOverride) {
        if (spotifyReadyOverride != null) dummySpotifyReadyFlow else MyspotiRuntime.api.ready
    }
    val collectedSpotifyReady by spotifyReadyFlow.collectAsState()
    val spotifyReady = spotifyReadyOverride ?: collectedSpotifyReady
    var lastAutoRetriedKey by remember { mutableStateOf<String?>(null) }

    val query = searchViewModel.query
    val activeFilter = searchViewModel.hubFilter
    val discovery = remember(exploreState, ytmOnlyNative) {
        SearchTrendsBuilder.build(exploreState, ytmOnly = ytmOnlyNative)
    }

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    var showYtmLogin by remember { mutableStateOf(false) }
    var preferredService by remember { mutableStateOf<ServiceSource?>(CrossServiceSearchBridge.preferredServiceForSession) }
    val activeReqId by searchViewModel.activeRequestId.collectAsState()
    var loggedFirstRowReqId by remember { mutableStateOf(0L) }

    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val dismissKeyboard: () -> Unit = {
        keyboard?.hide()
        focusManager.clearFocus()
        onKeyboardDismissed?.invoke()
    }
    DisposableEffect(Unit) {
        onDispose {
            // Dismiss soft keyboard & focus when switching away from Search (e.g., to Library).
            dismissKeyboard()
        }
    }
    val submitQuery: (String) -> Unit = { raw ->
        val clean = raw.trim()
        if (clean.isNotBlank()) {
            preferredService = nextPreferredServiceOnQueryInput(preferredService, query.trim(), clean)
            SearchHistoryPrefs.record(context, clean)
            searchViewModel.submitSearch(clean)
            dismissKeyboard()
        }
    }

    val pendingCrossRevision by CrossServiceSearchBridge.pendingRevision.collectAsState()
    var lastHandledCrossId by remember { mutableStateOf(0L) }
    LaunchedEffect(pendingCrossRevision) {
        val crossReq = CrossServiceSearchBridge.consumePendingSearch()
        if (crossReq != null && crossReq.id != lastHandledCrossId) {
            lastHandledCrossId = crossReq.id
            preferredService = dispatchCrossServiceOrResumeSearch(crossReq, query, searchViewModel)
        } else if (crossReq == null && lastHandledCrossId == 0L && query.isNotBlank()) {
            val curResults = searchViewModel.dualResults.value
            val needsResume = curResults.spotify.isEmpty &&
                curResults.ytm.isEmpty &&
                !searchViewModel.dualLoading.value &&
                !searchViewModel.dualError.value
            if (needsResume) {
                preferredService = dispatchCrossServiceOrResumeSearch(null, query, searchViewModel)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (autoLoadExplore) {
            ProfileCache.ensure(context)
        }
        TabReselect.search.collect {
            runCatching { focusRequester.requestFocus() }
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }

    LaunchedEffect(account.spotifyConnected, account.ytmConnected, ytmOnlyNative, autoLoadExplore) {
        if (autoLoadExplore) {
            DualHomeRepository.loadExplore()
        }
    }

    LaunchedEffect(
        spotifyReady,
        query,
        activeFilter,
        loading,
        dual.spotifyFailed,
        dual.spotifyConnected,
        account.spotifyConnected,
        ytmOnlyNative,
    ) {
        val cleanQuery = query.trim()
        val scopeKey = "${if (ytmOnlyNative) "YTM" else "HUB"}:${account.spotifyConnected}:${account.ytmConnected}:${activeFilter.name}"
        val retryKey = "$scopeKey|${cleanQuery.lowercase()}"
        if (spotifyReady &&
            account.spotifyConnected &&
            !ytmOnlyNative &&
            shouldAutoRetrySpotifySearch(activeFilter) &&
            cleanQuery.isNotBlank() &&
            dual.spotify.isEmpty &&
            !loading &&
            !searchViewModel.dualLoading.value &&
            (dual.spotifyFailed || !dual.spotifyConnected) &&
            lastAutoRetriedKey != retryKey
        ) {
            lastAutoRetriedKey = retryKey
            searchViewModel.retry()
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

    val bgColor = if (ytmOnlyNative) OrpheusColors.YtmBackground else OrpheusColors.Background
    val fieldBg = if (ytmOnlyNative) OrpheusColors.YtmSurface else OrpheusColors.Surface
    val dividerColor = if (ytmOnlyNative) Color(0xFF222222) else OrpheusColors.Divider
    val initial = ProfileCache.name?.trim()?.firstOrNull()?.uppercase()
        ?: account.ytmUser?.trim()?.firstOrNull()?.uppercase()
        ?: "M"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(bgColor)
                .statusBarsPadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(bottom = 10.dp),
        ) {
            OrpheusHeader(
                title = "Поиск",
                showLyreLogo = !ytmOnlyNative,
                showYtmLogo = ytmOnlyNative,
                avatarUrl = if (ytmOnlyNative) null else ProfileCache.imageUrl,
                initial = initial,
                avatarBg = if (ytmOnlyNative) OrpheusColors.YtmSurfaceRaised else OrpheusColors.SurfaceRaised,
                textColor = if (ytmOnlyNative) Color.White else OrpheusColors.TextPrimary,
                onAvatarClick = { navController.navigate(Routes.Settings.route) },
                applyStatusBarsPadding = false,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(fieldBg)
                        .padding(horizontal = 14.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        tint = OrpheusColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = "Треки, клипы, альбомы, артисты…",
                                color = OrpheusColors.TextSecondary,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { next ->
                                preferredService = nextPreferredServiceOnQueryInput(preferredService, query, next)
                                searchViewModel.search(next)
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { submitQuery(query) }),
                            textStyle = TextStyle(
                                color = if (ytmOnlyNative) Color.White else OrpheusColors.TextPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            cursorBrush = SolidColor(if (ytmOnlyNative) Color.White else OrpheusColors.AccentCoral),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable {
                                    preferredService = nextPreferredServiceOnQueryInput(preferredService, query, "")
                                    searchViewModel.search("")
                                },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Очистить",
                                tint = OrpheusColors.TextMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(fieldBg)
                        .pressable(0.92f) { launchVoiceSearch(context) },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Mic,
                        contentDescription = stringResource(R.string.voice_search),
                        tint = if (ytmOnlyNative) Color.White else OrpheusColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                HubSearchFilter.entries.forEach { chip ->
                    val active = activeFilter == chip
                    val chipBg = when {
                        ytmOnlyNative && active -> Color.White
                        ytmOnlyNative -> Color(0xFF1D1D1D)
                        active -> OrpheusColors.SurfaceMuted
                        else -> OrpheusColors.Surface
                    }
                    val chipText = when {
                        ytmOnlyNative && active -> Color(0xFF030303)
                        ytmOnlyNative -> Color.White
                        active -> OrpheusColors.TextPrimary
                        else -> OrpheusColors.TextSecondary
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(chipBg)
                            .clickable {
                                if (activeFilter != chip) {
                                    searchViewModel.selectHubFilter(chip)
                                }
                            }
                            .padding(horizontal = 13.dp),
                    ) {
                        Text(
                            text = chip.label,
                            color = chipText,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        val activeViewState = resolveHubSearchViewState(
            dual = dual,
            activeFilter = activeFilter,
            spotifyConnected = account.spotifyConnected,
            ytmConnected = account.ytmConnected,
            ytmOnlyNative = ytmOnlyNative,
            preferredService = preferredService,
            loading = loading,
            failed = failed,
            isQueryStale = loading && !dual.query.equals(query.trim(), ignoreCase = true) && dual.query.isNotBlank(),
        )
        val preloadEntries = remember(activeViewState.spRows, activeViewState.ytRows, activeViewState.showSpotifyQuietFooter, ytmOnlyNative, preferredService, query) {
            if (query.isBlank()) emptyList()
            else if (activeViewState.showSpotifyQuietFooter || (!ytmOnlyNative && preferredService == ServiceSource.YTM)) {
                activeViewState.ytRows + activeViewState.spRows
            } else {
                activeViewState.spRows + activeViewState.ytRows
            }
        }
        WarmSearchCovers(
            list = listState,
            entries = preloadEntries,
            queryKey = "${query.trim()}|$activeFilter",
        )
        LaunchedEffect(activeReqId, preloadEntries.size) {
            if (activeReqId > 0L && preloadEntries.isNotEmpty() && loggedFirstRowReqId != activeReqId) {
                loggedFirstRowReqId = activeReqId
                runCatching {
                    app.myspoti.host.android.Logbook.event(
                        category = "search",
                        stage = "first_row",
                        transitionId = activeReqId,
                        metrics = mapOf(
                            "rows" to preloadEntries.size.toString(),
                            "spRows" to activeViewState.spRows.size.toString(),
                            "ytRows" to activeViewState.ytRows.size.toString(),
                        ),
                    )
                }
            }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = bottomBarsSpace() + 16.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(bgColor),
        ) {

        if (query.isBlank()) {
            val headingColor = if (ytmOnlyNative) Color.White else OrpheusColors.TextPrimary
            val cardPrimaryColor = if (ytmOnlyNative) Color.White else OrpheusColors.TextPrimary
            val cardSecondaryColor = OrpheusColors.TextSecondary

            if (recentQueries.isNotEmpty()) {
                item(key = "recent-queries-hdr") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
                    ) {
                        Text(
                            text = "Недавние запросы",
                            color = headingColor,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Очистить",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { SearchHistoryPrefs.clear(context) }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                }
                items(recentQueries, key = { "rq:${it.lowercase()}" }) { itemQuery ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { submitQuery(itemQuery) }
                            .padding(horizontal = 20.dp, vertical = 9.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = null,
                            tint = OrpheusColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = itemQuery,
                            color = cardPrimaryColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Удалить",
                            tint = OrpheusColors.TextMuted,
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .clickable { SearchHistoryPrefs.remove(context, itemQuery) }
                                .padding(6.dp),
                        )
                    }
                }
            }

            if (discovery.trending.isNotEmpty()) {
                item(key = "trending-queries") {
                    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                        Text(
                            text = "Сейчас в тренде",
                            color = headingColor,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(10.dp))
                        discovery.trending.chunked(2).forEach { pair ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp),
                            ) {
                                pair.forEach { trend ->
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(fieldBg)
                                            .clickable { submitQuery(trend.query) }
                                            .padding(horizontal = 13.dp, vertical = 11.dp),
                                    ) {
                                        Text(
                                            text = trend.label,
                                            color = cardPrimaryColor,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (trend.subtitle.isNotBlank()) {
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = trend.subtitle,
                                                color = cardSecondaryColor,
                                                fontSize = 11.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            if (discovery.categories.isNotEmpty()) {
                item(key = "genre-categories") {
                    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Text(
                            text = "Жанры и настроения",
                            color = headingColor,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(10.dp))
                        discovery.categories.chunked(2).forEach { pair ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp),
                            ) {
                                pair.forEach { category ->
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(fieldBg)
                                            .clickable { submitQuery(category.query) }
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                    ) {
                                        Text(
                                            text = category.label,
                                            color = cardPrimaryColor,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else if (exploreState.loading && recentQueries.isEmpty() && discovery.trending.isEmpty()) {
                item(key = "explore-loading") {
                    SkeletonList(count = 4, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
                }
            }
            return@LazyColumn
        }

        if (suggestions.isNotEmpty()) {
            item(key = "live-suggestions") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(suggestions, key = { "sug:${it.lowercase()}" }) { suggestion ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(fieldBg)
                                .clickable { submitQuery(suggestion) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = OrpheusColors.TextSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = suggestion,
                                color = if (ytmOnlyNative) Color.White else OrpheusColors.TextPrimary,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        val viewState = activeViewState

        if (viewState.showFullLoading) {
            item(key = "loading") {
                SkeletonList(count = 6, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
            }
            return@LazyColumn
        }

        if (viewState.showTopLevelError) {
            item(key = "error") {
                com.music.spotui.ui.components.ErrorRetry(
                    message = stringResource(R.string.search_failed),
                    modifier = Modifier.padding(20.dp),
                    onRetry = { searchViewModel.retry() },
                )
            }
            return@LazyColumn
        }

        if (viewState.showYtmError) {
            item(key = "ytm-videos-error") {
                com.music.spotui.ui.components.ErrorRetry(
                    message = "Не удалось загрузить видео YouTube Music",
                    modifier = Modifier.padding(20.dp),
                    onRetry = { searchViewModel.retry() },
                )
            }
            return@LazyColumn
        }

        if (viewState.showYtmConnectPrompt) {
            item(key = "ytm-videos-connect") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 48.dp),
                ) {
                    Text(
                        text = "Видео доступны в YouTube Music",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Подключите аккаунт YouTube Music, чтобы искать и смотреть клипы.",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 13.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(50))
                            .background(OrpheusColors.AccentCoral)
                            .clickable { showYtmLogin = true }
                            .padding(horizontal = 22.dp),
                    ) {
                        Text(
                            text = "Войти в YT Music",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            return@LazyColumn
        }

        val showSpotifySection = viewState.showSpotifySection
        val showYtmSection = viewState.showYtmSection
        val spRows = viewState.spRows
        val ytRows = viewState.ytRows
        val bothServices = viewState.bothServices
        val spQuiet = viewState.showSpotifyQuietFooter
        val ytQuiet = viewState.showYtmQuietFooter
        val allEmpty = viewState.showAllEmpty || viewState.showVideosEmpty

        val renderQuietFooter: androidx.compose.foundation.lazy.LazyListScope.(String, String) -> Unit = { footerKey, label ->
            item(key = footerKey) {
                Text(
                    text = label,
                    color = OrpheusColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        }

        val renderSpotifySection: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
            item(key = "sp-section-hdr") {
                SearchServiceHeader(
                    service = ServiceSource.SPOTIFY,
                    title = if (bothServices && spRows.isNotEmpty()) "Spotify · ${spRows.size}" else "Spotify",
                )
            }
            if (spRows.isEmpty()) {
                item(key = "sp-empty") {
                    if (viewState.spLoading) {
                        SkeletonList(count = 3, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
                    } else if (dual.spotifyFailed) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = "Не удалось загрузить результаты Spotify",
                                color = OrpheusColors.TextSecondary,
                                fontSize = 12.5.sp,
                            )
                            Text(
                                text = "Повторить",
                                color = OrpheusColors.AccentCoral,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable { searchViewModel.retry() },
                            )
                        }
                    } else {
                        Text(
                            text = "В Spotify ничего не найдено",
                            color = OrpheusColors.TextMuted,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                        )
                    }
                }
            } else {
                items(spRows, key = { it.key }) { entry ->
                    GroupedSearchRow(
                        entry = entry,
                        swipeEnabled = !ytmOnlyNative,
                        rowBackground = bgColor,
                        onOpenTrack = { track ->
                            SearchHistoryPrefs.record(context, query)
                            dismissKeyboard()
                            val queue = dual.spotify.tracks.ifEmpty { listOf(track) }
                            YtmPlayback.playDualTrack(track, queue, contextName = "Поиск Spotify")
                        },
                        onOpenVideo = { video ->
                            SearchHistoryPrefs.record(context, query)
                            dismissKeyboard()
                            YtmPlayback.playVideo(video)
                        },
                        onOpenCard = { card ->
                            SearchHistoryPrefs.record(context, query)
                            dismissKeyboard()
                            openDualCard(navController, card)
                        },
                        onOpenMenu = { song ->
                            SearchHistoryPrefs.record(context, query)
                            menuSong = song
                        },
                    )
                }
            }
        }

        val renderYtmSection: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
            if (!ytmOnlyNative) {
                item(key = "ytm-section-hdr") {
                    SearchServiceHeader(
                        service = ServiceSource.YTM,
                        title = if (bothServices && ytRows.isNotEmpty()) "YouTube Music · ${ytRows.size}" else "YouTube Music",
                    )
                }
            }
            if (ytRows.isEmpty()) {
                item(key = "ytm-empty") {
                    if (viewState.ytLoading) {
                        SkeletonList(count = 4, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
                    } else if (dual.ytmFailed) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = "Не удалось загрузить результаты YouTube Music",
                                color = OrpheusColors.TextSecondary,
                                fontSize = 12.5.sp,
                            )
                            Text(
                                text = "Повторить",
                                color = if (ytmOnlyNative) Color.White else OrpheusColors.AccentCoral,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable { searchViewModel.retry() },
                            )
                        }
                    } else {
                        Text(
                            text = "В YouTube Music ничего не найдено",
                            color = OrpheusColors.TextMuted,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                        )
                    }
                }
            } else {
                items(ytRows, key = { it.key }) { entry ->
                    GroupedSearchRow(
                        entry = entry,
                        swipeEnabled = !ytmOnlyNative,
                        rowBackground = bgColor,
                        onOpenTrack = { track ->
                            SearchHistoryPrefs.record(context, query)
                            dismissKeyboard()
                            val queue = dual.ytm.tracks.ifEmpty { listOf(track) }
                            YtmPlayback.playDualTrack(track, queue, contextName = "Поиск YT Music")
                        },
                        onOpenVideo = { video ->
                            SearchHistoryPrefs.record(context, query)
                            dismissKeyboard()
                            YtmPlayback.playVideo(video)
                        },
                        onOpenCard = { card ->
                            SearchHistoryPrefs.record(context, query)
                            dismissKeyboard()
                            openDualCard(navController, card)
                        },
                        onOpenMenu = { song ->
                            SearchHistoryPrefs.record(context, query)
                            menuSong = song
                        },
                    )
                }
            }
            if (!account.ytmConnected && ytmOnlyNative) {
                item(key = "ytm-signin-hint") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(OrpheusColors.YtmSurface)
                            .clickable { showYtmLogin = true }
                            .padding(14.dp),
                    ) {
                        Text(
                            text = "Войдите в YouTube Music для персональных рекомендаций и библиотеки",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.5.sp,
                        )
                    }
                }
            }
        }

        val ytmFirst = !ytmOnlyNative && preferredService == ServiceSource.YTM
        if (allEmpty) {
            item(key = "search-empty-all") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 48.dp),
                ) {
                    Text(
                        text = viewState.emptyTitle,
                        color = OrpheusColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = viewState.emptyHint,
                        color = OrpheusColors.TextSecondary,
                        fontSize = 13.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    if (viewState.showSearchEverywhereAction) {
                        Spacer(Modifier.height(16.dp))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(50))
                                .background(OrpheusColors.AccentCoral)
                                .clickable {
                                    if (activeFilter != HubSearchFilter.ALL) {
                                        searchViewModel.selectHubFilter(HubSearchFilter.ALL)
                                    }
                                }
                                .padding(horizontal = 22.dp),
                        ) {
                            Text(
                                text = "Искать везде",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        } else if (spQuiet) {
            renderYtmSection()
            renderQuietFooter("sp-quiet-footer", "Spotify · совпадений нет")
        } else if (ytQuiet) {
            renderSpotifySection()
            renderQuietFooter("ytm-quiet-footer", "YouTube Music · совпадений нет")
        } else if (ytmFirst) {
            if (showYtmSection) renderYtmSection()
            if (showYtmSection && showSpotifySection) {
                item(key = "svc-divider") {
                    HorizontalDivider(
                        color = dividerColor,
                        thickness = 1.dp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                    )
                }
            }
            if (showSpotifySection) renderSpotifySection()
        } else {
            if (showSpotifySection) renderSpotifySection()
            if (showSpotifySection && showYtmSection) {
                item(key = "svc-divider") {
                    HorizontalDivider(
                        color = dividerColor,
                        thickness = 1.dp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                    )
                }
            }
            if (showYtmSection) renderYtmSection()
        }
    }
    }
}

internal enum class HubSearchSectionMode {
    LOADING_ALL,
    TOP_LEVEL_ERROR,
    ALL_EMPTY,
    VIDEOS_EMPTY,
    YTM_CONNECT_FOR_VIDEOS,
    BOTH_SP_FIRST,
    BOTH_YTM_FIRST,
    SP_ONLY,
    YTM_ONLY,
}

internal data class HubSearchViewState(
    val showSpotifySection: Boolean,
    val showYtmSection: Boolean,
    val bothServices: Boolean,
    val spRows: List<HubSearchEntry>,
    val ytRows: List<HubSearchEntry>,
    val showFullLoading: Boolean,
    val showTopLevelError: Boolean,
    val showAllEmpty: Boolean,
    val showVideosEmpty: Boolean,
    val showYtmConnectPrompt: Boolean,
    val showYtmError: Boolean,
    val showSpotifyQuietFooter: Boolean,
    val showYtmQuietFooter: Boolean,
    val emptyTitle: String,
    val emptyHint: String,
    val showSearchEverywhereAction: Boolean,
    val sectionMode: HubSearchSectionMode,
    val spLoading: Boolean = false,
    val ytLoading: Boolean = false,
)

internal fun nextPreferredServiceOnQueryInput(
    currentPreferred: ServiceSource?,
    previousQuery: String,
    nextQuery: String,
): ServiceSource? {
    if (nextQuery != previousQuery || nextQuery.isBlank()) {
        CrossServiceSearchBridge.clearPreference()
        return null
    }
    return currentPreferred
}

internal fun dispatchCrossServiceOrResumeSearch(
    crossReq: CrossServiceSearchBridge.CrossSearchRequest?,
    currentQuery: String,
    searchViewModel: com.music.spotui.ui.viewmodel.SearchViewModel,
): ServiceSource? {
    if (crossReq != null) {
        if (searchViewModel.hubFilter != HubSearchFilter.ALL) {
            // Reset filter directly before searching crossReq.query so selectHubFilter cannot fire a premature searchDual on a stale query.
            searchViewModel.hubFilter = HubSearchFilter.ALL
        }
        searchViewModel.search(crossReq.query)
        return crossReq.preferredService
    }
    if (currentQuery.isNotBlank()) {
        searchViewModel.search(currentQuery)
        return CrossServiceSearchBridge.preferredServiceForSession
    }
    CrossServiceSearchBridge.clearPreference()
    return null
}

internal fun shouldAutoRetrySpotifySearch(activeFilter: HubSearchFilter): Boolean =
    activeFilter != HubSearchFilter.VIDEOS

internal fun resolveHubSearchViewState(
    dual: DualSearchResult,
    activeFilter: HubSearchFilter,
    spotifyConnected: Boolean,
    ytmConnected: Boolean,
    ytmOnlyNative: Boolean,
    preferredService: ServiceSource?,
    loading: Boolean,
    failed: Boolean,
    isQueryStale: Boolean,
): HubSearchViewState {
    val effectiveDual = if (isQueryStale && loading) DualSearchResult() else dual
    val isVideosFilter = activeFilter == HubSearchFilter.VIDEOS

    if (isVideosFilter) {
        val ytRows = buildSectionRows(effectiveDual.ytm, HubSearchFilter.VIDEOS)
        val ytmAvailable = ytmConnected ||
            ytmOnlyNative ||
            preferredService == ServiceSource.YTM ||
            ytRows.isNotEmpty() ||
            effectiveDual.ytmFailed
        val showFullLoading = loading && ytRows.isEmpty()
        val showYtmError = !showFullLoading && effectiveDual.ytmFailed && ytRows.isEmpty()
        val showYtmConnectPrompt = !showFullLoading && !showYtmError && !ytmAvailable && ytRows.isEmpty()
        val showVideosEmpty = !showFullLoading && !showYtmError && !showYtmConnectPrompt && ytRows.isEmpty()
        val sectionMode = when {
            showFullLoading -> HubSearchSectionMode.LOADING_ALL
            showYtmConnectPrompt -> HubSearchSectionMode.YTM_CONNECT_FOR_VIDEOS
            showVideosEmpty -> HubSearchSectionMode.VIDEOS_EMPTY
            else -> HubSearchSectionMode.YTM_ONLY
        }
        return HubSearchViewState(
            showSpotifySection = false,
            showYtmSection = !showFullLoading && !showYtmConnectPrompt && !showVideosEmpty && (ytRows.isNotEmpty() || showYtmError),
            bothServices = false,
            spRows = emptyList(),
            ytRows = ytRows,
            showFullLoading = showFullLoading,
            showTopLevelError = false,
            showAllEmpty = false,
            showVideosEmpty = showVideosEmpty,
            showYtmConnectPrompt = showYtmConnectPrompt,
            showYtmError = showYtmError,
            showSpotifyQuietFooter = false,
            showYtmQuietFooter = false,
            emptyTitle = "Видео не найдены",
            emptyHint = "Попробуйте искать во всех разделах.",
            showSearchEverywhereAction = true,
            sectionMode = sectionMode,
            spLoading = false,
            ytLoading = showFullLoading || (loading && !effectiveDual.isComplete && !effectiveDual.ytmFailed),
        )
    }

    val showFullLoading = loading && effectiveDual.spotify.isEmpty && effectiveDual.ytm.isEmpty
    val showTopLevelError = !showFullLoading && failed && effectiveDual.spotify.isEmpty && effectiveDual.ytm.isEmpty
    val showSpotifySection = !ytmOnlyNative && (spotifyConnected || !effectiveDual.spotify.isEmpty)
    val showYtmSection = ytmConnected || ytmOnlyNative || !effectiveDual.ytm.isEmpty || preferredService == ServiceSource.YTM

    val spRows = if (showSpotifySection) buildSectionRows(effectiveDual.spotify, activeFilter) else emptyList()
    val ytRows = if (showYtmSection) buildSectionRows(effectiveDual.ytm, activeFilter) else emptyList()
    val spPending = showSpotifySection && spRows.isEmpty() && (effectiveDual.spotifyPending || (loading && !effectiveDual.isComplete) || effectiveDual.spotifyFailed)
    val ytPending = showYtmSection && ytRows.isEmpty() && (effectiveDual.ytmPending || (loading && !effectiveDual.isComplete) || effectiveDual.ytmFailed)
    val spLoading = showSpotifySection &&
        (effectiveDual.spotifyPending || (loading && !effectiveDual.isComplete && !effectiveDual.spotifyFailed)) &&
        activeFilter != HubSearchFilter.VIDEOS
    val ytLoading = showYtmSection &&
        (effectiveDual.ytmPending || (loading && !effectiveDual.isComplete && !effectiveDual.ytmFailed))
    val bothServices = !ytmOnlyNative && showSpotifySection && showYtmSection
    val spQuiet = bothServices && spRows.isEmpty() && !spPending && ytRows.isNotEmpty()
    val ytQuiet = bothServices && ytRows.isEmpty() && !ytPending && spRows.isNotEmpty()
    val allEmpty = !showFullLoading && !showTopLevelError &&
        bothServices && spRows.isEmpty() && ytRows.isEmpty() && !spPending && !ytPending

    val sectionMode = when {
        showFullLoading -> HubSearchSectionMode.LOADING_ALL
        showTopLevelError -> HubSearchSectionMode.TOP_LEVEL_ERROR
        allEmpty -> HubSearchSectionMode.ALL_EMPTY
        bothServices && preferredService == ServiceSource.YTM -> HubSearchSectionMode.BOTH_YTM_FIRST
        bothServices -> HubSearchSectionMode.BOTH_SP_FIRST
        showSpotifySection -> HubSearchSectionMode.SP_ONLY
        else -> HubSearchSectionMode.YTM_ONLY
    }
    return HubSearchViewState(
        showSpotifySection = showSpotifySection,
        showYtmSection = showYtmSection,
        bothServices = bothServices,
        spRows = spRows,
        ytRows = ytRows,
        showFullLoading = showFullLoading,
        showTopLevelError = showTopLevelError,
        showAllEmpty = allEmpty,
        showVideosEmpty = false,
        showYtmConnectPrompt = false,
        showYtmError = false,
        showSpotifyQuietFooter = spQuiet,
        showYtmQuietFooter = ytQuiet,
        emptyTitle = "Совпадений нет",
        emptyHint = if (activeFilter != HubSearchFilter.ALL) "Попробуйте искать во всех разделах." else "Проверьте название трека или имя артиста.",
        showSearchEverywhereAction = activeFilter != HubSearchFilter.ALL,
        sectionMode = sectionMode,
        spLoading = spLoading,
        ytLoading = ytLoading,
    )
}

internal sealed class HubSearchEntry(val key: String) {
    data class TrackEntry(val track: DualTrackItem) : HubSearchEntry("t:${track.service}:${track.uri.ifBlank { track.id }}")
    data class VideoEntry(val video: VideoClipItem) : HubSearchEntry("v:${video.service}:${video.videoId}")
    data class CardEntry(val card: DualCardItem) : HubSearchEntry("c:${card.service}:${card.kind}:${card.uri.ifBlank { card.id }}")
}

internal fun buildSectionRows(bucket: ServiceSearchBucket, filter: HubSearchFilter): List<HubSearchEntry> {
    val rows = when (filter) {
        HubSearchFilter.ALL -> {
            val displayedTracks = bucket.tracks.take(6)
            val displayedTrackVideoIds = buildSet {
                displayedTracks.forEach { t ->
                    if (t.id.isNotBlank()) add(t.id)
                    val fromUri = t.uri.substringAfterLast(':')
                    if (fromUri.isNotBlank()) add(fromUri)
                }
            }
            val uniqueVideos = bucket.videos.filterNot { it.videoId in displayedTrackVideoIds }
            displayedTracks.map { HubSearchEntry.TrackEntry(it) } +
                uniqueVideos.take(5).map { HubSearchEntry.VideoEntry(it) } +
                bucket.albums.take(2).map { HubSearchEntry.CardEntry(it) } +
                bucket.playlists.take(2).map { HubSearchEntry.CardEntry(it) } +
                bucket.artists.take(2).map { HubSearchEntry.CardEntry(it) }
        }
        HubSearchFilter.TRACKS -> bucket.tracks.map { HubSearchEntry.TrackEntry(it) }
        HubSearchFilter.VIDEOS -> bucket.videos.map { HubSearchEntry.VideoEntry(it) }
        HubSearchFilter.PLAYLISTS -> (bucket.playlists + bucket.albums).map { HubSearchEntry.CardEntry(it) }
        HubSearchFilter.ARTISTS -> bucket.artists.map { HubSearchEntry.CardEntry(it) }
    }
    return rows.distinctBy { it.key }
}

@Composable
private fun SearchServiceHeader(
    service: ServiceSource,
    title: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        ServiceInlineIcon(service = service, size = 18.dp)
        Text(
            text = title,
            color = OrpheusColors.TextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun GroupedSearchRow(
    entry: HubSearchEntry,
    swipeEnabled: Boolean,
    rowBackground: Color,
    onOpenTrack: (DualTrackItem) -> Unit,
    onOpenVideo: (VideoClipItem) -> Unit,
    onOpenCard: (DualCardItem) -> Unit,
    onOpenMenu: (SongsModel) -> Unit,
) {
    val rowCoverSizePx = with(LocalDensity.current) { SEARCH_ROW_COVER_SIZE.roundToPx() }
    when (entry) {
        is HubSearchEntry.TrackEntry -> {
            val t = entry.track
            val asSong = remember(t) { DualCatalogService.toSongsModel(t) }
            val trackUri = if (t.service == ServiceSource.YTM) "ytmusic:track:${t.id}" else "spotify:track:${t.id}"
            val liked = SongPlayer.library[trackUri] == true
            val subtitle = buildString {
                if (t.artist.isNotBlank()) append(t.artist)
                if (t.album.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(t.album)
                }
                if (t.durationMs > 0L) {
                    if (isNotEmpty()) append(" · ")
                    append(formatMillis(t.durationMs))
                }
            }
            val rowContent: @Composable () -> Unit = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenTrack(t) }
                        .padding(horizontal = 20.dp, vertical = 7.dp),
                ) {
                    // Clean 48×48 dp square cover without corner badges (Ticket 04 / DESIGN.md)
                    val trackCover = remember(t.coverUri, t.uri) { resolveCoverTileUrl(t.coverUri, t.uri) }
                    GlideImage(
                        transition = CrossFade,
                        model = trackCover,
                        contentDescription = t.title,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = { it.applyCoverCropSpec(rowCoverSizePx) },
                        failure = placeholder(R.drawable.placeholder),
                        loading = placeholder(R.drawable.placeholder),
                        modifier = Modifier
                            .size(SEARCH_ROW_COVER_SIZE)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp, end = 8.dp),
                    ) {
                        Text(
                            text = t.title,
                            color = OrpheusColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                color = OrpheusColors.TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    com.music.spotui.ui.components.DoubleLikeHeartButton(
                        liked = liked,
                        requestProvider = {
                            t.id.takeIf { it.isNotBlank() }?.let {
                                com.music.spotui.data.repository.DoubleLikeRequest(
                                    service = t.service,
                                    trackId = it,
                                    title = t.title,
                                    artist = t.artist,
                                    album = t.album,
                                    durationMs = t.durationMs,
                                    currentlyLiked = liked,
                                )
                            }
                        },
                        onSingleTap = {
                            DualCatalogService.toggleSingleLike(
                                service = t.service,
                                id = t.id,
                                title = t.title,
                                artist = t.artist,
                                durationMs = t.durationMs,
                                liked = !liked,
                            )
                        },
                        hitSize = 36.dp,
                        heartSize = 16.dp,
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable { onOpenMenu(asSong) },
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreHoriz,
                            contentDescription = stringResource(R.string.content_description_context_menu),
                            tint = OrpheusColors.TextMuted,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            if (swipeEnabled) {
                com.music.spotui.ui.components.SwipeToQueue(
                    song = asSong,
                    rightOnly = true,
                    rowBackground = rowBackground,
                ) { rowContent() }
            } else {
                rowContent()
            }
        }
        is HubSearchEntry.VideoEntry -> {
            val v = entry.video
            val resolvedThumb = remember(v.thumbnailUrl, v.videoId) {
                resolveCoverTileUrl(v.thumbnailUrl, "ytmusic:video:${v.videoId}")
            }
            val subtitle = listOfNotNull(
                v.subtitle.takeIf { it.isNotBlank() },
                v.durationText.takeIf { it.isNotBlank() },
                "Клип",
            ).joinToString(" · ")
            val asSong = remember(v) {
                DualCatalogService.toSongsModel(
                    DualTrackItem(
                        id = v.videoId,
                        uri = "ytmusic:track:${v.videoId}",
                        title = v.title,
                        artist = v.subtitle.ifBlank { "YouTube Music" },
                        coverUri = resolvedThumb,
                        service = ServiceSource.YTM,
                        playUrl = "ytmusic:track:${v.videoId}",
                    ),
                )
            }
            val rowContent: @Composable () -> Unit = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenVideo(v) }
                        .padding(horizontal = 20.dp, vertical = 7.dp),
                ) {
                    // Clean 48×48 dp square cover without corner badges
                    GlideImage(
                        transition = CrossFade,
                        model = resolvedThumb,
                        contentDescription = v.title,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = { it.applyCoverCropSpec(rowCoverSizePx) },
                        failure = placeholder(R.drawable.placeholder),
                        loading = placeholder(R.drawable.placeholder),
                        modifier = Modifier
                            .size(SEARCH_ROW_COVER_SIZE)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp, end = 8.dp),
                    ) {
                        Text(
                            text = v.title,
                            color = OrpheusColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = subtitle,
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
                            .clickable { onOpenMenu(asSong) },
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreHoriz,
                            contentDescription = stringResource(R.string.content_description_context_menu),
                            tint = OrpheusColors.TextMuted,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            if (swipeEnabled) {
                com.music.spotui.ui.components.SwipeToQueue(
                    song = asSong,
                    rightOnly = true,
                    rowBackground = rowBackground,
                ) { rowContent() }
            } else {
                rowContent()
            }
        }
        is HubSearchEntry.CardEntry -> {
            val c = entry.card
            val isArtist = c.kind == MediaKind.ARTIST
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenCard(c) }
                    .padding(horizontal = 20.dp, vertical = 7.dp),
            ) {
                // Clean 48×48 dp cover without corner badges
                val cardCover = remember(c.coverUri, c.uri) { resolveCoverTileUrl(c.coverUri, c.uri) }
                GlideImage(
                    transition = CrossFade,
                    model = cardCover,
                    contentDescription = c.title,
                    contentScale = ContentScale.Crop,
                    requestBuilderTransform = { it.applyCoverCropSpec(rowCoverSizePx) },
                    failure = placeholder(R.drawable.placeholder),
                    loading = placeholder(R.drawable.placeholder),
                    modifier = Modifier
                        .size(SEARCH_ROW_COVER_SIZE)
                        .clip(if (isArtist) CircleShape else RoundedCornerShape(10.dp)),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp, end = 8.dp),
                ) {
                    Text(
                        text = c.title,
                        color = OrpheusColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = c.subtitle,
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun openDualCard(navController: NavController, card: DualCardItem) {
    when (card.service) {
        ServiceSource.SPOTIFY -> when (card.kind) {
            MediaKind.ARTIST -> navController.navigate(artistRoute(card.title, card.id))
            MediaKind.ALBUM -> navController.navigate(albumRoute(card.title, card.artist, card.id))
            else -> navController.navigate(playlistRoute(card.id, card.title))
        }
        ServiceSource.YTM -> when (card.kind) {
            MediaKind.ARTIST -> navController.navigate(artistRoute(card.title, "ytmusic:artist:${card.id.removePrefix("ytmusic:artist:")}"))
            MediaKind.ALBUM -> navController.navigate(albumRoute(card.title, card.artist, "ytmusic:album:${card.id.removePrefix("ytmusic:album:")}"))
            else -> navController.navigate(playlistRoute("ytmusic:playlist:${card.id.removePrefix("ytmusic:playlist:").removePrefix("VL")}", card.title))
        }
    }
}

private fun formatMillis(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "$min:%02d".format(sec)
}
