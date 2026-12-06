package com.music.spotui.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.MediaKind
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSearchBucket
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.OrpheusHeader
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.SkeletonList
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.launchVoiceSearch
import com.music.spotui.ui.components.pressable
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
    ARTISTS("Артисты"),
}

private val QuickSearchHints = listOf(
    "Tame Impala",
    "Cyberpunk 2077 OST",
    "Anime OST",
    "Synthwave",
    "Fred again..",
    "NieR:Automata",
)

/**
 * Screen 03: Orpheus Hub Grouped Search.
 * Filter chips (`Всё`, `Треки`, `Видео / клипы`, `Плейлисты`, `Артисты`) and two clear sections
 * (**Spotify** and **YouTube Music**) with clean `48×48 dp` covers without corner badges.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HubSearchScreen(
    navController: NavController,
    searchViewModel: com.music.spotui.ui.viewmodel.SearchViewModel,
) {
    GroupedDualSearchScreen(
        navController = navController,
        searchViewModel = searchViewModel,
        ytmOnlyNative = false,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupedDualSearchScreen(
    navController: NavController,
    searchViewModel: com.music.spotui.ui.viewmodel.SearchViewModel,
    ytmOnlyNative: Boolean,
) {
    val context = LocalContext.current
    val dual by searchViewModel.dualResults.collectAsState()
    val loading by searchViewModel.dualLoading.collectAsState()
    val failed by searchViewModel.dualError.collectAsState()
    val account by AccountRepository.status.collectAsState()

    val query = searchViewModel.query
    val activeFilter = searchViewModel.hubFilter

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    var showYtmLogin by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val dismissKeyboard = { keyboard?.hide(); focusManager.clearFocus() }

    LaunchedEffect(Unit) {
        ProfileCache.ensure(context)
        if (query.isNotBlank()) searchViewModel.search(query)
        TabReselect.search.collect {
            runCatching { focusRequester.requestFocus() }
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

    val bgColor = if (ytmOnlyNative) OrpheusColors.YtmBackground else OrpheusColors.Background
    val fieldBg = if (ytmOnlyNative) OrpheusColors.YtmSurface else OrpheusColors.Surface
    val dividerColor = if (ytmOnlyNative) Color(0xFF222222) else OrpheusColors.Divider

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = bottomBarsSpace() + 16.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor),
    ) {
        item(key = "header") {
            val initial = ProfileCache.name?.trim()?.firstOrNull()?.uppercase()
                ?: account.ytmUser?.trim()?.firstOrNull()?.uppercase()
                ?: "M"
            OrpheusHeader(
                title = if (ytmOnlyNative) "Поиск" else "Поиск",
                showLyreLogo = !ytmOnlyNative,
                showYtmLogo = ytmOnlyNative,
                avatarUrl = if (ytmOnlyNative) null else ProfileCache.imageUrl,
                initial = initial,
                avatarBg = if (ytmOnlyNative) OrpheusColors.YtmSurfaceRaised else OrpheusColors.SurfaceRaised,
                textColor = if (ytmOnlyNative) Color.White else OrpheusColors.TextPrimary,
                onAvatarClick = { navController.navigate(Routes.Settings.route) },
            )
        }

        stickyHeader(key = "search-bar") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bgColor)
                    .padding(bottom = 8.dp),
            ) {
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
                                    text = "Трек, артист, OST или ремикс…",
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = { searchViewModel.search(it) },
                                singleLine = true,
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
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Очистить",
                                tint = OrpheusColors.TextMuted,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { searchViewModel.search("") },
                            )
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
                                .clickable { searchViewModel.hubFilter = chip }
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
        }

        if (query.isBlank()) {
            item(key = "quick-prompts") {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Text(
                        text = "Популярные запросы",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(10.dp))
                    QuickSearchHints.chunked(2).forEach { pair ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                        ) {
                            pair.forEach { hint ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(fieldBg)
                                        .clickable { searchViewModel.search(hint) }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                ) {
                                    Text(
                                        text = hint,
                                        color = OrpheusColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            return@LazyColumn
        }

        if (loading && dual.spotify.isEmpty && dual.ytm.isEmpty) {
            item(key = "loading") {
                SkeletonList(count = 6, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
            }
            return@LazyColumn
        }

        if (failed && dual.spotify.isEmpty && dual.ytm.isEmpty) {
            item(key = "error") {
                com.music.spotui.ui.components.ErrorRetry(
                    message = stringResource(R.string.search_failed),
                    modifier = Modifier.padding(20.dp),
                    onRetry = { searchViewModel.retry() },
                )
            }
            return@LazyColumn
        }

        // ── Section 1: Spotify ──
        if (!ytmOnlyNative && account.spotifyConnected) {
            item(key = "sp-section-hdr") {
                SearchServiceHeader(
                    service = ServiceSource.SPOTIFY,
                    title = "Spotify",
                )
            }
            val spRows = buildSectionRows(dual.spotify, activeFilter)
            if (spRows.isEmpty()) {
                item(key = "sp-empty") {
                    Text(
                        text = if (activeFilter == HubSearchFilter.VIDEOS) "Видео и клипы доступны в секции YouTube Music"
                        else "В Spotify ничего не найдено",
                        color = OrpheusColors.TextMuted,
                        fontSize = 12.5.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
            } else {
                items(spRows, key = { it.key }) { entry ->
                    GroupedSearchRow(
                        entry = entry,
                        onOpenTrack = { track ->
                            dismissKeyboard()
                            val queue = dual.spotify.tracks.ifEmpty { listOf(track) }
                            YtmPlayback.playDualTrack(track, queue, contextName = "Поиск Spotify")
                        },
                        onOpenVideo = { video ->
                            dismissKeyboard()
                            YtmPlayback.playVideo(video)
                        },
                        onOpenCard = { card ->
                            dismissKeyboard()
                            openDualCard(navController, card)
                        },
                        onOpenMenu = { song -> menuSong = song },
                    )
                }
            }

            if (account.ytmConnected) {
                item(key = "svc-divider") {
                    HorizontalDivider(
                        color = dividerColor,
                        thickness = 1.dp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                    )
                }
            }
        }

        // ── Section 2: YouTube Music ──
        if (account.ytmConnected) {
            if (!ytmOnlyNative) {
                item(key = "ytm-section-hdr") {
                    SearchServiceHeader(
                        service = ServiceSource.YTM,
                        title = "YouTube Music",
                    )
                }
            }
            val ytRows = buildSectionRows(dual.ytm, activeFilter)
            if (ytRows.isEmpty()) {
                item(key = "ytm-empty") {
                    Text(
                        text = "В YouTube Music ничего не найдено",
                        color = OrpheusColors.TextMuted,
                        fontSize = 12.5.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
            } else {
                items(ytRows, key = { it.key }) { entry ->
                    GroupedSearchRow(
                        entry = entry,
                        onOpenTrack = { track ->
                            dismissKeyboard()
                            val queue = dual.ytm.tracks.ifEmpty { listOf(track) }
                            YtmPlayback.playDualTrack(track, queue, contextName = "Поиск YT Music")
                        },
                        onOpenVideo = { video ->
                            dismissKeyboard()
                            YtmPlayback.playVideo(video)
                        },
                        onOpenCard = { card ->
                            dismissKeyboard()
                            openDualCard(navController, card)
                        },
                        onOpenMenu = { song -> menuSong = song },
                    )
                }
            }
        } else if (ytmOnlyNative) {
            item(key = "ytm-signin-hint") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(OrpheusColors.YtmSurface)
                        .clickable { showYtmLogin = true }
                        .padding(16.dp),
                ) {
                    Text(
                        text = "Войдите в YouTube Music, чтобы искать треки, клипы и плейлисты",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

private sealed class HubSearchEntry(val key: String) {
    data class TrackEntry(val track: DualTrackItem) : HubSearchEntry("t:${track.service}:${track.uri.ifBlank { track.id }}")
    data class VideoEntry(val video: VideoClipItem) : HubSearchEntry("v:${video.service}:${video.videoId}")
    data class CardEntry(val card: DualCardItem) : HubSearchEntry("c:${card.service}:${card.kind}:${card.uri.ifBlank { card.id }}")
}

private fun buildSectionRows(bucket: ServiceSearchBucket, filter: HubSearchFilter): List<HubSearchEntry> {
    val rows = when (filter) {
        HubSearchFilter.ALL -> {
            bucket.tracks.take(4).map { HubSearchEntry.TrackEntry(it) } +
                bucket.videos.take(2).map { HubSearchEntry.VideoEntry(it) } +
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
    onOpenTrack: (DualTrackItem) -> Unit,
    onOpenVideo: (VideoClipItem) -> Unit,
    onOpenCard: (DualCardItem) -> Unit,
    onOpenMenu: (SongsModel) -> Unit,
) {
    when (entry) {
        is HubSearchEntry.TrackEntry -> {
            val t = entry.track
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenTrack(t) }
                    .padding(horizontal = 20.dp, vertical = 7.dp),
            ) {
                // Clean 48×48 dp square cover without corner badges (Ticket 04 / DESIGN.md)
                GlideImage(
                    transition = CrossFade,
                    model = t.coverUri,
                    contentDescription = t.title,
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    loading = placeholder(R.drawable.placeholder),
                    modifier = Modifier
                        .size(48.dp)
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
                Icon(
                    imageVector = Icons.Default.MoreHoriz,
                    contentDescription = null,
                    tint = OrpheusColors.TextMuted,
                    modifier = Modifier
                        .size(34.dp)
                        .clickable { onOpenMenu(DualCatalogService.toSongsModel(t)) }
                        .padding(6.dp),
                )
            }
        }
        is HubSearchEntry.VideoEntry -> {
            val v = entry.video
            val subtitle = listOfNotNull(
                v.subtitle.takeIf { it.isNotBlank() },
                v.durationText.takeIf { it.isNotBlank() },
                "Клип",
            ).joinToString(" · ")
            val asSong = DualCatalogService.toSongsModel(
                DualTrackItem(
                    id = v.videoId,
                    uri = "ytmusic:track:${v.videoId}",
                    title = v.title,
                    artist = v.subtitle.ifBlank { "YouTube Music" },
                    coverUri = v.thumbnailUrl,
                    service = ServiceSource.YTM,
                    playUrl = "ytmusic:track:${v.videoId}",
                ),
            )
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
                    model = v.thumbnailUrl,
                    contentDescription = v.title,
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    loading = placeholder(R.drawable.placeholder),
                    modifier = Modifier
                        .size(48.dp)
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
                Icon(
                    imageVector = Icons.Default.MoreHoriz,
                    contentDescription = null,
                    tint = OrpheusColors.TextMuted,
                    modifier = Modifier
                        .size(34.dp)
                        .clickable { onOpenMenu(asSong) }
                        .padding(6.dp),
                )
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
                GlideImage(
                    transition = CrossFade,
                    model = c.coverUri,
                    contentDescription = c.title,
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    loading = placeholder(R.drawable.placeholder),
                    modifier = Modifier
                        .size(48.dp)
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
            MediaKind.ALBUM -> navController.navigate(albumRoute(card.title, card.artist, "ytmusic:album:${card.id}"))
            else -> navController.navigate(playlistRoute("ytmusic:playlist:${card.id.removePrefix("VL")}", card.title))
        }
    }
}

private fun formatMillis(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "$min:%02d".format(sec)
}
