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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.best
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.local.HubLibraryFilter
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import com.music.spotui.data.local.HubLibrarySort
import com.music.spotui.data.local.HubLibrarySortEngine
import com.music.spotui.data.local.HubRecentOpenedStore
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.CrossServiceFeatures
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.Graph
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.components.LookSheet
import com.music.spotui.ui.components.SearchClearButton
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.OrpheusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Screen 19: Orpheus Hub Library.
 * - Filters: `Все | Spotify | YT Music | Скачанные ↓`
 * - Pinned duo on top: `Любимые Spotify` + `Любимые YT Music`
 * - No local playlists
 * - 4-mode sort (`Недавние ⇅` by `lastOpenedAt` + interleaved unopened items, `По сервисам`,
 *   `А–Я`, `Сначала скачанные`), while `Spotify` / `YT Music` filter keeps native service order.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun HubLibraryScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val account by AccountRepository.status.collectAsState()

    var filter by rememberSaveable { mutableStateOf(HubLibraryFilter.ALL) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sortSheetOpen by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var combinedMixLoading by remember { mutableStateOf(false) }
    var rawItems by remember { mutableStateOf<List<HubLibraryItem>>(emptyList()) }

    val sort = HubRecentOpenedStore.sort
    val storeVersion = HubRecentOpenedStore.version

    suspend fun loadItems() {
        loading = true
        try {
            val loaded = withContext(Dispatchers.IO) {
            coroutineScope {
                val spDef = if (account.spotifyConnected) {
                    async {
                        val resp = runCatching {
                            Graph.api.getLibraryRoot().first { it !is Response.Loading }
                        }.getOrNull() as? Response.Success
                        resp?.data.orEmpty()
                    }
                } else null

                val spArtistsDef = if (account.spotifyConnected) {
                    async { runCatching { Graph.api.getFollowedArtists() }.getOrDefault(emptyList()) }
                } else null

                val ytmDef = if (account.ytmConnected) {
                    async {
                        runCatching { YtmSessionManager.library.playlists() }.getOrDefault(emptyList())
                    }
                } else null

                val ytmAlbumsDef = if (account.ytmConnected) {
                    async { runCatching { YtmSessionManager.library.albums() }.getOrDefault(emptyList()) }
                } else null

                val ytmArtistsDef = if (account.ytmConnected) {
                    async { runCatching { YtmSessionManager.library.artists() }.getOrDefault(emptyList()) }
                } else null

                val spEntries = spDef?.await().orEmpty()
                val spArtists = spArtistsDef?.await().orEmpty()
                val ytmPlaylists = ytmDef?.await().orEmpty()
                val ytmAlbums = ytmAlbumsDef?.await().orEmpty()
                val ytmArtists = ytmArtistsDef?.await().orEmpty()

                val out = ArrayList<HubLibraryItem>()

                if (account.spotifyConnected) {
                    val likedUri = "spotify:collection:tracks"
                    out += HubLibraryItem(
                        id = Api.LIKED_SONGS_ID,
                        uri = likedUri,
                        name = "Любимые треки",
                        subtitle = "Spotify",
                        coverUri = Api.LIKED_COVER,
                        service = ServiceSource.SPOTIFY,
                        isPlaylist = true,
                        isPinnedLiked = true,
                        isDownloaded = OfflineCollections.isDownloaded(likedUri),
                        lastOpenedAt = HubRecentOpenedStore.lastOpenedAt(likedUri),
                    )
                    spEntries.filter {
                        !it.isFolder &&
                            it.spotifyId != Api.LIKED_SONGS_ID &&
                            it.spotifyId != Api.LOCAL_FILES_ID &&
                            it.spotifyId != Api.DOWNLOADS_ID &&
                            it.spotifyId != Api.EPISODES_ID &&
                            !it.spotifyId.startsWith(LOCAL_PLAYLIST_PREFIX)
                    }.forEach { e ->
                        val itemUri = e.uri.ifBlank {
                            if (e.isPlaylist) "spotify:playlist:${e.spotifyId}" else "spotify:album:${e.spotifyId}"
                        }
                        out += HubLibraryItem(
                            id = e.spotifyId,
                            uri = itemUri,
                            name = e.name,
                            subtitle = e.subtitle,
                            coverUri = e.coverUri,
                            service = ServiceSource.SPOTIFY,
                            isPlaylist = e.isPlaylist,
                            isPinnedLiked = false,
                            isServicePinned = e.pinned,
                            isDownloaded = OfflineCollections.isDownloaded(itemUri),
                            lastOpenedAt = HubRecentOpenedStore.lastOpenedAt(itemUri),
                            artists = e.artists,
                            kind = if (e.isPlaylist) HubLibraryKind.PLAYLIST else HubLibraryKind.ALBUM,
                        )
                    }
                    spArtists.filter { it.id.isNotBlank() }.forEach { a ->
                        val itemUri = "spotify:artist:${a.id}"
                        out += HubLibraryItem(
                            id = a.id,
                            uri = itemUri,
                            name = a.name,
                            subtitle = "Исполнитель",
                            coverUri = a.coverUri,
                            service = ServiceSource.SPOTIFY,
                            isPlaylist = false,
                            isDownloaded = false,
                            lastOpenedAt = HubRecentOpenedStore.lastOpenedAt(itemUri),
                            kind = HubLibraryKind.ARTIST,
                        )
                    }
                }

                if (account.ytmConnected) {
                    val likedYtmUri = "ytmusic:collection:liked"
                    out += HubLibraryItem(
                        id = "ytm-liked",
                        uri = likedYtmUri,
                        name = "Любимые треки",
                        subtitle = "YT Music",
                        coverUri = "",
                        service = ServiceSource.YTM,
                        isPlaylist = true,
                        isPinnedLiked = true,
                        isDownloaded = OfflineCollections.isDownloaded(likedYtmUri),
                        lastOpenedAt = HubRecentOpenedStore.lastOpenedAt(likedYtmUri),
                        kind = HubLibraryKind.PLAYLIST,
                    )
                    ytmPlaylists.filterNot { it.uri.endsWith(":LM") }.forEach { pl ->
                        val cleanId = pl.uri.substringAfterLast(':').removePrefix("VL")
                        val itemUri = "ytmusic:playlist:$cleanId"
                        val sub = listOfNotNull(
                            pl.owner,
                            pl.trackCount.takeIf { it > 0 }?.let { "$it треков" },
                        ).joinToString(" · ").ifBlank { "Плейлист" }
                        out += HubLibraryItem(
                            id = cleanId,
                            uri = itemUri,
                            name = pl.name,
                            subtitle = sub,
                            coverUri = pl.images.best(250)?.url.orEmpty(),
                            service = ServiceSource.YTM,
                            isPlaylist = true,
                            isPinnedLiked = false,
                            isServicePinned = false,
                            isDownloaded = OfflineCollections.isDownloaded(itemUri),
                            lastOpenedAt = HubRecentOpenedStore.lastOpenedAt(itemUri),
                            kind = HubLibraryKind.PLAYLIST,
                        )
                    }
                    ytmAlbums.forEach { al ->
                        val cleanId = al.uri.substringAfterLast(':')
                        val itemUri = "ytmusic:album:$cleanId"
                        val artistText = al.artists.joinToString(", ") { it.name }
                        out += HubLibraryItem(
                            id = cleanId,
                            uri = itemUri,
                            name = al.name,
                            subtitle = artistText.ifBlank { "Альбом" },
                            coverUri = al.images.best(250)?.url.orEmpty(),
                            service = ServiceSource.YTM,
                            isPlaylist = false,
                            isDownloaded = OfflineCollections.isDownloaded(itemUri),
                            lastOpenedAt = HubRecentOpenedStore.lastOpenedAt(itemUri),
                            artists = artistText,
                            kind = HubLibraryKind.ALBUM,
                        )
                    }
                    ytmArtists.forEach { ar ->
                        val cleanId = ar.uri.substringAfterLast(':')
                        val itemUri = "ytmusic:artist:$cleanId"
                        out += HubLibraryItem(
                            id = cleanId,
                            uri = itemUri,
                            name = ar.name,
                            subtitle = "Исполнитель",
                            coverUri = ar.images.best(250)?.url.orEmpty(),
                            service = ServiceSource.YTM,
                            isPlaylist = false,
                            isDownloaded = false,
                            lastOpenedAt = HubRecentOpenedStore.lastOpenedAt(itemUri),
                            kind = HubLibraryKind.ARTIST,
                        )
                    }
                }
                out.distinctBy { "${it.service}:${it.kind}:${it.uri}" }
            }
        }
        rawItems = loaded
        } finally {
            loading = false
        }
    }

    LaunchedEffect(account.spotifyConnected, account.ytmConnected) {
        HubRecentOpenedStore.init(context)
        ProfileCache.ensure(context)
        loadItems()
    }

    val shown by remember(rawItems, filter, sort, query, storeVersion) {
        derivedStateOf {
            // Refresh lastOpenedAt & downloaded flags from stores reactively
            val updated = rawItems.map { item ->
                item.copy(
                    lastOpenedAt = HubRecentOpenedStore.lastOpenedAt(item.uri),
                    isDownloaded = OfflineCollections.isDownloaded(item.uri),
                )
            }
            HubLibrarySortEngine.arrange(updated, filter, sort, query)
        }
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
                    val selected = sort == option
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                HubRecentOpenedStore.chooseSort(option)
                                sortSheetOpen = false
                            }
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        Text(
                            text = hubSortLabel(option),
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
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(OrpheusColors.SurfaceRaised)
                    .pressable(0.92f) { navController.navigate(Routes.Settings.route) },
            ) {
                val avatarUrl = ProfileCache.imageUrl
                if (!avatarUrl.isNullOrBlank()) {
                    GlideImage(
                        transition = CrossFade,
                        model = avatarUrl,
                        contentDescription = "Настройки",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                    )
                } else {
                    Text(initial, color = OrpheusColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Filter chips: Всё · Скачанное · Spotify · YT Music · Плейлисты · Альбомы · Артисты
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 10.dp),
        ) {
            HubLibChip("Всё", null, filter == HubLibraryFilter.ALL) { filter = HubLibraryFilter.ALL }
            HubLibChip("Скачанное", null, filter == HubLibraryFilter.DOWNLOADED) {
                filter = if (filter == HubLibraryFilter.DOWNLOADED) HubLibraryFilter.ALL else HubLibraryFilter.DOWNLOADED
            }
            HubLibChip("Spotify", OrpheusColors.SpotifyBrand, filter == HubLibraryFilter.SPOTIFY) {
                filter = if (filter == HubLibraryFilter.SPOTIFY) HubLibraryFilter.ALL else HubLibraryFilter.SPOTIFY
            }
            HubLibChip("YT Music", OrpheusColors.YouTubeMusicBrand, filter == HubLibraryFilter.YTM) {
                filter = if (filter == HubLibraryFilter.YTM) HubLibraryFilter.ALL else HubLibraryFilter.YTM
            }
            HubLibChip("Плейлисты", null, filter == HubLibraryFilter.PLAYLISTS) {
                filter = if (filter == HubLibraryFilter.PLAYLISTS) HubLibraryFilter.ALL else HubLibraryFilter.PLAYLISTS
            }
            HubLibChip("Альбомы", null, filter == HubLibraryFilter.ALBUMS) {
                filter = if (filter == HubLibraryFilter.ALBUMS) HubLibraryFilter.ALL else HubLibraryFilter.ALBUMS
            }
            HubLibChip("Артисты", null, filter == HubLibraryFilter.ARTISTS) {
                filter = if (filter == HubLibraryFilter.ARTISTS) HubLibraryFilter.ALL else HubLibraryFilter.ARTISTS
            }
        }

        // Sort bar (shows current sort in Все / Скачанные; native label in service tabs)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
        ) {
            val isServiceNative = filter == HubLibraryFilter.SPOTIFY || filter == HubLibraryFilter.YTM
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .then(if (isServiceNative) Modifier else Modifier.pressable(0.96f) { sortSheetOpen = true })
                    .padding(vertical = 4.dp),
            ) {
                Icon(Icons.Default.SwapVert, null, tint = OrpheusColors.TextSecondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isServiceNative) "Порядок сервиса" else "${hubSortLabel(sort)} ⇅",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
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

        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    try {
                        loadItems()
                    } finally {
                        refreshing = false
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                contentPadding = PaddingValues(top = 6.dp, bottom = bottomBarsSpace() + 16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (filter == HubLibraryFilter.ALL && query.isBlank() && (account.spotifyConnected || account.ytmConnected)) {
                    item(key = "combined-liked-mix") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(OrpheusColors.SurfaceElevated)
                                .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
                                .pressable(0.985f) {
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
                                }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Box(Modifier.size(7.dp).clip(CircleShape).background(OrpheusColors.SpotifyBrand))
                                    Box(Modifier.size(7.dp).clip(CircleShape).background(OrpheusColors.YouTubeMusicBrand))
                                }
                                Column {
                                    Text(
                                        text = "Общий микс любимых",
                                        color = OrpheusColors.TextPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "Spotify + YT Music в одной очереди",
                                        color = OrpheusColors.TextSecondary,
                                        fontSize = 11.5.sp,
                                    )
                                }
                            }
                            if (combinedMixLoading) {
                                CircularProgressIndicator(
                                    color = OrpheusColors.AccentCoral,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(OrpheusColors.AccentCoral),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = "Запустить общий микс любимых",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                if (loading && shown.isEmpty()) {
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
                } else if (shown.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = when (filter) {
                                HubLibraryFilter.DOWNLOADED -> "Нет скачанных плейлистов"
                                HubLibraryFilter.ARTISTS -> "Нет сохранённых артистов"
                                HubLibraryFilter.ALBUMS -> "Нет сохранённых альбомов"
                                else -> "Медиатека пуста"
                            },
                            color = OrpheusColors.TextSecondary,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                } else {
                    items(shown, key = { "${it.service}:${it.kind}:${it.uri}" }) { item ->
                        HubLibraryRow(item = item) {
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

@Composable
private fun HubLibChip(
    label: String,
    dotColor: Color?,
    active: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (active) OrpheusColors.SurfaceMuted else OrpheusColors.Surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Text(
            text = label,
            color = if (active) OrpheusColors.TextPrimary else OrpheusColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HubLibraryRow(
    item: HubLibraryItem,
    onClick: () -> Unit,
) {
    val dotColor = if (item.service == ServiceSource.SPOTIFY) OrpheusColors.SpotifyBrand else OrpheusColors.YouTubeMusicBrand
    val svcLabel = if (item.service == ServiceSource.SPOTIFY) "Spotify" else "YT Music"
    val subText = buildString {
        append(svcLabel)
        if (!item.isPinnedLiked && item.subtitle.isNotBlank()) {
            val clean = item.subtitle.removePrefix("Плейлист • ").removePrefix("Playlist • ").trim()
            if (clean.isNotBlank() && !clean.equals(svcLabel, ignoreCase = true)) {
                append(" · ")
                append(clean)
            }
        }
        if (item.isDownloaded) append(" · офлайн")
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
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(coverShape)
                    .background(OrpheusColors.SurfaceRaised),
            ) {
                if (item.coverUri.isNotBlank()) {
                    GlideImage(
                        transition = CrossFade,
                        model = item.coverUri,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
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
