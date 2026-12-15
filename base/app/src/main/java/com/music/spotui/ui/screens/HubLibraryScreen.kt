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
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import com.music.spotui.data.api.ScreenCache
import com.music.spotui.data.local.CollectionCompositionInput
import com.music.spotui.data.local.CollectionOfflineSnapshot
import com.music.spotui.data.local.HubLibraryFacets
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import com.music.spotui.data.local.HubLibraryOfflineSummaryEngine
import com.music.spotui.data.local.HubLibrarySort
import com.music.spotui.data.local.HubLibrarySortEngine
import com.music.spotui.data.local.HubRecentOpenedStore
import com.music.spotui.data.local.canonicalLibraryCollectionUri
import com.music.spotui.data.offline.OfflineCollection
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.SnapshotUpdateStatus
import com.music.spotui.data.offline.downloadKeyOf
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
import com.music.spotui.ui.theme.OrpheusLyreMark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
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
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun HubLibraryScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val account by AccountRepository.status.collectAsState()

    var downloadedOnly by rememberSaveable { mutableStateOf(false) }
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
    var loading by remember { mutableStateOf(true) }
    var combinedMixLoading by remember { mutableStateOf(false) }
    var rawItems by remember { mutableStateOf<List<HubLibraryItem>>(emptyList()) }
    val accountKey = "${account.spotifyConnected}:${account.spotifyUser.orEmpty()}|${account.ytmConnected}:${account.ytmUser.orEmpty()}"
    var cachedCompositions by remember { mutableStateOf<Map<String, CollectionCompositionInput>>(emptyMap()) }
    val summaryEngine = remember { HubLibraryOfflineSummaryEngine() }
    var offlineSummaries by remember { mutableStateOf<Map<String, CollectionOfflineSnapshot>>(emptyMap()) }

    val sort = HubRecentOpenedStore.sort
    val storeVersion = HubRecentOpenedStore.version

    suspend fun loadItems() {
        loading = true
        try {
            val (loaded, localCompositions) = withContext(Dispatchers.IO) {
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
                        isDownloaded = false,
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
                            isDownloaded = false,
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
                        isDownloaded = false,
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
                            isDownloaded = false,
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
                            isDownloaded = false,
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
                val deduped = out.distinctBy { "${it.service}:${it.kind}:${it.uri}" }
                val cachedMap = if (OfflineStore.tracks.isEmpty()) {
                    emptyMap()
                } else {
                    buildMap {
                        deduped.forEach { item ->
                            val canonical = canonicalLibraryCollectionUri(item.uri)
                            if (item.kind == HubLibraryKind.ARTIST || OfflineCollections.collections.containsKey(canonical)) {
                                return@forEach
                            }
                            val input = when {
                                canonical == "spotify:collection:tracks" -> ScreenCache.liked.read()?.let { songs ->
                                    CollectionCompositionInput(
                                        canonicalUri = canonical,
                                        trackIds = songs.map(::downloadKeyOf),
                                        isCompleteSnapshot = ScreenCache.likedFullAt() != null,
                                        tracked = false,
                                    )
                                }
                                item.kind == HubLibraryKind.ALBUM -> ScreenCache.albumPage(item.id).read()?.let { page ->
                                    CollectionCompositionInput(
                                        canonicalUri = canonical,
                                        trackIds = page.tracks.map(::downloadKeyOf),
                                        isCompleteSnapshot = page.complete,
                                        tracked = false,
                                    )
                                }
                                item.kind == HubLibraryKind.PLAYLIST -> ScreenCache.page(item.id).read()?.let { page ->
                                    CollectionCompositionInput(
                                        canonicalUri = canonical,
                                        trackIds = page.tracks.map(::downloadKeyOf),
                                        isCompleteSnapshot = page.complete,
                                        tracked = false,
                                    )
                                }
                                else -> null
                            }
                            if (input != null) put(canonical, input)
                        }
                    }
                }
                deduped to cachedMap
            }
        }
        rawItems = loaded
        cachedCompositions = localCompositions
        } finally {
            loading = false
        }
    }

    LaunchedEffect(accountKey) {
        summaryEngine.onAccountChanged(accountKey)
        offlineSummaries = emptyMap()
        cachedCompositions = emptyMap()
    }

    LaunchedEffect(accountKey, cachedCompositions) {
        snapshotFlow {
            val tracked = OfflineCollections.collections.values.toList()
            val downloadedIds = OfflineStore.tracks.keys.toSet()
            tracked to downloadedIds
        }
            .map { (tracked, downloadedIds) ->
                val mergedInputs = LinkedHashMap<String, CollectionCompositionInput>(cachedCompositions.size + tracked.size)
                mergedInputs.putAll(cachedCompositions)
                tracked.forEach { col ->
                    val input = toCollectionCompositionInput(col)
                    mergedInputs[input.canonicalUri] = input
                }
                summaryEngine.rebuild(
                    accountKey = accountKey,
                    collections = mergedInputs.values,
                    downloadedTrackIds = downloadedIds,
                )
            }
            .flowOn(Dispatchers.Default)
            .collect { published ->
                offlineSummaries = published
            }
    }

    LaunchedEffect(account.spotifyConnected, account.ytmConnected) {
        HubRecentOpenedStore.init(context)
        ProfileCache.ensure(context)
        loadItems()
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
            if (!loading || rawItems.isNotEmpty()) {
                Text(
                    text = "Найдено ${shown.size}",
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
                if (facets.isDefault && query.isBlank() && (account.spotifyConnected || account.ytmConnected)) {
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
                                OrpheusLyreMark(modifier = Modifier.size(18.dp), strokeWidth = 34f)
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
                                        tint = Color(0xFF200913),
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
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 32.dp, vertical = 48.dp),
                        ) {
                            val hasFiltersOrQuery = !facets.isDefault || query.isNotBlank()
                            Text(
                                text = if (hasFiltersOrQuery) "Совпадений нет" else "Медиатека пуста",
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

private val FACET_ACTIVE_BG = Color(0xFFFFCAD4)
private val FACET_ACTIVE_FG = Color(0xFF35121B)
private val FACET_INACTIVE_FG = Color(0xFFE4DEEE)
private val LIBRARY_DOWNLOADED_GREEN = Color(0xFF4ADE80)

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
    onClick: () -> Unit,
) {
    val dotColor = if (item.service == ServiceSource.SPOTIFY) OrpheusColors.SpotifyBrand else OrpheusColors.YouTubeMusicBrand
    val svcLabel = if (item.service == ServiceSource.SPOTIFY) "Spotify" else "YT Music"
    val isFullyDownloaded = item.isFullyDownloaded
    val subText = buildString {
        append(svcLabel)
        if (!item.isPinnedLiked && item.subtitle.isNotBlank()) {
            val clean = item.subtitle.removePrefix("Плейлист • ").removePrefix("Playlist • ").trim()
            if (clean.isNotBlank() && !clean.equals(svcLabel, ignoreCase = true)) {
                append(" · ")
                append(clean)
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
