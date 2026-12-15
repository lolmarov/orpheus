package com.music.spotui.ui.screens

import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText

import androidx.compose.ui.res.stringResource

import com.music.spotui.ui.components.pressable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import app.myspoti.engine.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.CategoryShelf
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.NetworkMonitor
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.AiDjLaunchHost
import com.music.spotui.ui.components.AiWaveformGlyph
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.ShelfSection
import com.music.spotui.ui.components.ShelfStyle
import com.music.spotui.ui.components.Snackbar
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.OrpheusHubColors
import com.music.spotui.ui.theme.OrpheusHubRadii
import com.music.spotui.ui.theme.OrpheusHubSpacing
import com.music.spotui.ui.viewmodel.CategoryViewModel

@Composable
fun CategoryScreen(
    navController: NavController,
    genre: String,
    title: String,
    browseId: String = "",
    params: String = "",
    query: String = "",
) {
    val viewModel: CategoryViewModel = viewModel()
    val useNativeSpotify = AppModePref.mode == AppMode.SPOTIFY && browseId.isBlank()

    if (useNativeSpotify) {
        LaunchedEffect(genre) { viewModel.load(genre) }
        val shelves by viewModel.shelves.collectAsState()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(com.music.spotui.ui.theme.AppBackground)
                .statusBarsPadding()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp, 12.dp, 16.dp, 8.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.accessibility_navigate_back),
                    tint = AppText,
                    modifier = Modifier
                        .wideClickable(horizontal = 8.dp, vertical = 10.dp) { navController.popBackStack() }
                        .size(40.dp)
                        .padding(8.dp)
                )
                Text(
                    text = title,
                    fontWeight = FontWeight.Bold,
                    color = AppText,
                    fontSize = 22.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }

            when (val resp = shelves) {
                is Response.Loading -> Loader()
                is Response.Success -> {
                    val data = resp.data
                    val showGroupedShelves = data.size > 1 || data.any { it.title.isNotBlank() }
                    if (showGroupedShelves) {
                        CategoryShelvesList(data, navController)
                    } else {
                        CategoryGrid(data.flatMap { it.entries }, navController)
                    }
                }
                else -> Box(modifier = Modifier.padding(20.dp, 60.dp)) { Snackbar(showMessage = stringResource(R.string.couldnt_load, title)) }
            }
        }
        return
    }

    HubCategoryCatalogScreen(
        navController = navController,
        viewModel = viewModel,
        genre = genre,
        title = title,
        browseId = browseId,
        params = params,
        query = query,
    )
}

internal enum class CategoryLoadKind {
    LOADING,
    CONTENT,
    ERROR,
    EMPTY,
}

internal data class CategoryCatalogUiState(
    val kind: CategoryLoadKind,
    val visibleSections: List<DualRecSection>,
    val showServiceSwitcher: Boolean,
    val hasSpotify: Boolean,
    val hasYtm: Boolean,
)

internal fun isFallbackSearchSection(section: DualRecSection): Boolean =
    section.id.startsWith("sp-cat-search-") || section.id.startsWith("yt-cat-search-")

internal fun resolveCategoryCatalogUi(
    sections: List<DualRecSection>,
    selectedService: ServiceSource?,
    loading: Boolean,
    hasConnectedService: Boolean,
    isOffline: Boolean,
    hadError: Boolean,
): CategoryCatalogUiState {
    val nonEmpty = sections.filter { it.cards.isNotEmpty() || it.tracks.isNotEmpty() || it.videos.isNotEmpty() }
    val hasSp = nonEmpty.any { it.service == ServiceSource.SPOTIFY }
    val hasYt = nonEmpty.any { it.service == ServiceSource.YTM }
    val showSwitcher = hasSp && hasYt
    val visible = if (showSwitcher && selectedService != null) {
        nonEmpty.filter { it.service == selectedService }
    } else {
        nonEmpty
    }
    val kind = when {
        loading && nonEmpty.isEmpty() -> CategoryLoadKind.LOADING
        nonEmpty.isNotEmpty() -> CategoryLoadKind.CONTENT
        isOffline || hadError || !hasConnectedService -> CategoryLoadKind.ERROR
        else -> CategoryLoadKind.EMPTY
    }
    return CategoryCatalogUiState(
        kind = kind,
        visibleSections = visible,
        showServiceSwitcher = showSwitcher,
        hasSpotify = hasSp,
        hasYtm = hasYt,
    )
}

@Composable
internal fun CategoryServiceSwitcher(
    selected: ServiceSource?,
    onSelect: (ServiceSource?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = listOf(
        null to "Все",
        ServiceSource.SPOTIFY to "Spotify",
        ServiceSource.YTM to "YT Music",
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = OrpheusHubSpacing.HorizontalPadding, vertical = 6.dp),
    ) {
        options.forEach { (svc, label) ->
            val active = selected == svc
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = OrpheusHubSpacing.MinTouchTarget)
                    .clip(OrpheusHubRadii.FilterPillShape)
                    .background(if (active) OrpheusHubColors.FilterChipActiveBg else OrpheusHubColors.FilterChipInactiveBg)
                    .clickable { onSelect(svc) }
                    .padding(horizontal = 16.dp),
            ) {
                Text(
                    text = label,
                    color = if (active) OrpheusHubColors.FilterChipActiveFg else OrpheusHubColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun CategoryFallbackBadge(
    section: DualRecSection,
    modifier: Modifier = Modifier,
) {
    if (!isFallbackSearchSection(section)) return
    Text(
        text = "Плейлисты по запросу",
        color = OrpheusHubColors.Peach,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier.padding(horizontal = OrpheusHubSpacing.HorizontalPadding, vertical = 2.dp),
    )
}

@Composable
private fun HubCategoryCatalogScreen(
    navController: NavController,
    viewModel: CategoryViewModel,
    genre: String,
    title: String,
    browseId: String,
    params: String,
    query: String,
) {
    val context = LocalContext.current
    val catalog by viewModel.hubCatalog.collectAsState()
    val account by AccountRepository.status.collectAsState()
    val isOnline = if (NetworkMonitor.isInitialized) NetworkMonitor.online.value else true
    var selectedService by remember(genre, title, browseId, params) { mutableStateOf<ServiceSource?>(null) }
    var showAiDj by remember { mutableStateOf(false) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }

    LaunchedEffect(genre, title, browseId, params) {
        viewModel.loadHubCatalog(genre = genre, title = title, browseId = browseId, params = params)
    }

    val hasConnected = account.spotifyConnected || account.ytmConnected
    val ui = remember(catalog, selectedService, hasConnected, isOnline) {
        resolveCategoryCatalogUi(
            sections = catalog.sections,
            selectedService = selectedService,
            loading = catalog.loading,
            hasConnectedService = hasConnected,
            isOffline = !isOnline,
            hadError = !isOnline,
        )
    }

    AiDjLaunchHost(
        open = showAiDj,
        navController = navController,
        initialPrompt = query.ifBlank { title },
        onDismiss = { showAiDj = false },
    )
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusHubColors.Background)
            .statusBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = OrpheusHubSpacing.HorizontalPadding, top = 10.dp, bottom = 10.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.accessibility_navigate_back),
                tint = OrpheusHubColors.TextPrimary,
                modifier = Modifier
                    .wideClickable(horizontal = 8.dp, vertical = 10.dp) { navController.popBackStack() }
                    .size(36.dp)
                    .padding(6.dp),
            )
            Text(
                text = title,
                color = OrpheusHubColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        CategoryAiDjBanner(
            title = title,
            onClick = { showAiDj = true },
            modifier = Modifier.padding(horizontal = OrpheusHubSpacing.HorizontalPadding, vertical = 4.dp),
        )

        if (ui.showServiceSwitcher) {
            CategoryServiceSwitcher(
                selected = selectedService,
                onSelect = { selectedService = it },
            )
        }

        when (ui.kind) {
            CategoryLoadKind.LOADING -> {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    CircularProgressIndicator(
                        color = OrpheusHubColors.Coral,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
            CategoryLoadKind.ERROR -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 28.dp, vertical = 40.dp),
                ) {
                    Text(
                        text = when {
                            !isOnline -> "Нет подключения к сети"
                            !hasConnected -> "Подключите Spotify или YouTube Music"
                            else -> "Не удалось загрузить подборки для «$title»"
                        },
                        color = OrpheusHubColors.TextSecondary,
                        fontSize = 14.sp,
                    )
                    if (hasConnected) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = OrpheusHubSpacing.MinTouchTarget)
                                .clip(RoundedCornerShape(OrpheusHubRadii.Action))
                                .background(OrpheusHubColors.SurfaceRaised)
                                .clickable {
                                    viewModel.loadHubCatalog(
                                        genre = genre,
                                        title = title,
                                        browseId = browseId,
                                        params = params,
                                        force = true,
                                    )
                                }
                                .padding(horizontal = 20.dp),
                        ) {
                            Text(
                                text = "Повторить",
                                color = OrpheusHubColors.Coral,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
            CategoryLoadKind.EMPTY -> {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 28.dp),
                ) {
                    Text(
                        text = "Подборки для «$title» не найдены — попробуйте «ИИ DJ» выше",
                        color = OrpheusHubColors.TextSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
            CategoryLoadKind.CONTENT -> {
                val visible = ui.visibleSections
                if (visible.size == 1 &&
                    visible[0].cards.isNotEmpty() &&
                    visible[0].tracks.isEmpty() &&
                    visible[0].videos.isEmpty()
                ) {
                    val single = visible[0]
                    SingleCategoryCardGrid(
                        section = single,
                        onCardClick = { YtmPlayback.openRecCard(navController, it) },
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(top = 6.dp, bottom = bottomBarsSpace() + 16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(visible, key = { "cat-${it.service}-${it.id}" }) { section ->
                            Column {
                                CategoryFallbackBadge(section = section)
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
        }
    }
}

@Composable
private fun CategoryAiDjBanner(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(OrpheusHubRadii.Action))
            .background(OrpheusHubColors.SurfaceRaised)
            .pressable(0.98f, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            AiWaveformGlyph(color = OrpheusHubColors.Coral)
            Column {
                Text(
                    text = "Поток ИИ DJ",
                    color = OrpheusHubColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Персональная волна по теме «$title»",
                    color = OrpheusHubColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = "Открыть ›",
            color = OrpheusHubColors.Coral,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun SingleCategoryCardGrid(
    section: DualRecSection,
    onCardClick: (com.music.spotui.data.repository.DualRecCard) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = OrpheusHubSpacing.HorizontalPadding, end = OrpheusHubSpacing.HorizontalPadding, top = 14.dp, bottom = 6.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = section.title,
                    color = OrpheusHubColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isFallbackSearchSection(section)) {
                    Text(
                        text = "Плейлисты по запросу",
                        color = OrpheusHubColors.Peach,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            ServiceInlineIcon(service = section.service, size = 15.dp)
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(start = OrpheusHubSpacing.HorizontalPadding, end = OrpheusHubSpacing.HorizontalPadding, top = 6.dp, bottom = bottomBarsSpace() + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(section.cards, key = { "${it.service}:${it.uri.ifBlank { it.id }}" }) { card ->
                HubRecCardTile(
                    card = card,
                    showServiceBadge = false,
                    showSubtitleServiceIcon = true,
                    onClick = { onCardClick(card) },
                )
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun CategoryShelvesList(shelves: List<CategoryShelf>, navController: NavController) {
    if (shelves.isEmpty()) {
        Box(modifier = Modifier.padding(20.dp, 40.dp)) { Snackbar(showMessage = stringResource(R.string.nothing_here)) }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(bottom = bottomBarsSpace() + 16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(shelves, key = { idx, s -> "sp-cat-shelf-$idx-${s.title}" }) { _, shelf ->
            if (shelf.title.isNotBlank()) {
                Text(
                    text = shelf.title,
                    color = AppText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(16.dp, 18.dp, 16.dp, 6.dp),
                )
            } else {
                Spacer(Modifier.height(10.dp))
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 10.dp),
            ) {
                itemsIndexed(shelf.entries, key = { idx, e -> "$idx:${e.uri.ifBlank { e.spotifyId }}" }) { _, entry ->
                    Column(
                        modifier = Modifier
                            .pressable(
                                0.96f,
                                onPressHint = {
                                    if (entry.isPlaylist) ContextViewModel.prefetch("playlist", entry.spotifyId)
                                },
                            ) {
                                navController.navigate(categoryEntryRoute(entry))
                            }
                            .width(150.dp)
                            .padding(6.dp),
                    ) {
                        GlideImage(
                            transition = CrossFade,
                            modifier = Modifier
                                .size(150.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            model = entry.coverUri,
                            contentScale = ContentScale.Crop,
                            failure = placeholder(R.drawable.placeholder),
                            loading = placeholder(R.drawable.placeholder),
                            contentDescription = "",
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = entry.name,
                            color = AppText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = entry.subtitle,
                            color = AppMuted,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            minLines = 2,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun CategoryGrid(entries: List<LibraryEntry>, navController: NavController) {
    if (entries.isEmpty()) {
        Box(modifier = Modifier.padding(20.dp, 40.dp)) { Snackbar(showMessage = stringResource(R.string.nothing_here)) }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(com.music.spotui.ui.components.windowSize().columns(2, 200.dp)),
        contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, com.music.spotui.ui.components.bottomBarsSpace()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(entries) { entry ->
            Column(
                modifier = Modifier.pressable(0.96f, onPressHint = { if (entry.isPlaylist) ContextViewModel.prefetch("playlist", entry.spotifyId) }) {
                    navController.navigate(categoryEntryRoute(entry))
                }
                    
            ) {
                GlideImage(
                    transition = CrossFade,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(6.dp)),
                    model = entry.coverUri,
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    loading = placeholder(R.drawable.placeholder),
                    contentDescription = "",
                )
                Text(
                    text = entry.name,
                    color = AppText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 16.sp,
                    // Two lines tall either way: every card of a grid row ends at the same height.
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Text(
                    text = entry.subtitle,
                    color = Color.Gray,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Where a card of a browse category opens, by the kind its uri says (both looks). */
internal fun categoryEntryRoute(entry: com.music.spotui.data.entity.LibraryEntry): String = when (entry.uri.substringBeforeLast(':')) {
    "spotify:show", "spotify:audiobook" -> com.music.spotui.ui.navigation.showRoute(entry.spotifyId, entry.name)
    "spotify:episode", "spotify:chapter" -> com.music.spotui.ui.navigation.episodeRoute(entry.spotifyId, entry.name)
    else -> if (entry.isPlaylist) playlistRoute(entry.spotifyId, entry.name) else com.music.spotui.ui.navigation.albumRoute(entry.name, entry.subtitle, entry.spotifyId)
}
