package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import androidx.compose.material.icons.filled.MoreVert
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.DualCoverBox
import com.music.spotui.ui.components.ServiceCornerBadge
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.theme.OrpheusColors

/**
 * Categorized recommendations screen opened from Hub Home / Explore "Все ›" links
 * (`spotify`, `ytm`, `releases`, or `videos`).
 * For `spotify` and `ytm`, renders every non-empty API shelf/category with its original title
 * and horizontal carousel (matching FigCraft `10_Hub_AllRecs_Categorized`).
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun AllRecommendationsScreen(
    navController: NavController,
    service: String,
) {
    val context = LocalContext.current
    val homeState by DualHomeRepository.homeState.collectAsState()
    val exploreState by DualHomeRepository.exploreState.collectAsState()
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }

    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    LaunchedEffect(service) {
        when (service) {
            "releases", "videos" -> DualHomeRepository.loadExplore()
            else -> DualHomeRepository.loadHome()
        }
    }

    val title = when (service) {
        "spotify" -> "От Spotify"
        "ytm" -> "От YT Music"
        "releases" -> "Новые релизы"
        "videos" -> "Клипы и лайвы"
        else -> "Все рекомендации"
    }
    val inlineService = when (service) {
        "spotify" -> ServiceSource.SPOTIFY
        "ytm", "videos" -> ServiceSource.YTM
        else -> null
    }
    val isCategorizedService = service == "spotify" || service == "ytm"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.Background)
            .statusBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 20.dp, top = 10.dp, bottom = 12.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.accessibility_navigate_back),
                tint = OrpheusColors.TextPrimary,
                modifier = Modifier
                    .wideClickable(horizontal = 8.dp, vertical = 10.dp) { navController.popBackStack() }
                    .size(36.dp)
                    .padding(6.dp),
            )
            if (inlineService != null) {
                ServiceInlineIcon(inlineService, size = 22.dp)
            }
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isCategorizedService) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(OrpheusColors.Surface)
                        .border(1.dp, Color(0xFF262D42), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "По категориям",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        if (isCategorizedService) {
            val sections = remember(service, homeState.spotifySections, homeState.spotifyShelf, homeState.ytmShelves, homeState.ytmShelf) {
                when (service) {
                    "spotify" -> homeState.spotifySections
                        .filter { it.cards.isNotEmpty() || it.tracks.isNotEmpty() || it.videos.isNotEmpty() }
                        .ifEmpty {
                            if (homeState.spotifyShelf.isNotEmpty()) {
                                listOf(
                                    DualRecSection(
                                        id = "sp-fallback",
                                        title = "Рекомендации Spotify",
                                        service = ServiceSource.SPOTIFY,
                                        cards = homeState.spotifyShelf,
                                    ),
                                )
                            } else emptyList()
                        }
                    "ytm" -> homeState.ytmShelves
                        .filter { it.cards.isNotEmpty() || it.tracks.isNotEmpty() || it.videos.isNotEmpty() }
                        .ifEmpty {
                            if (homeState.ytmShelf.isNotEmpty()) {
                                listOf(
                                    DualRecSection(
                                        id = "ytm-fallback",
                                        title = "Подборки YouTube Music",
                                        service = ServiceSource.YTM,
                                        cards = homeState.ytmShelf,
                                    ),
                                )
                            } else emptyList()
                        }
                    else -> emptyList()
                }
            }

            if (sections.isEmpty()) {
                EmptyListHint(
                    if (homeState.loading) "Загружаем категории…"
                    else "Пока нет рекомендаций — потяните или обновите главную ленту",
                )
            } else {
                ServiceCatalogShelvesList(
                    sections = sections,
                    service = service,
                    homeState = homeState,
                    onCardClick = { YtmPlayback.openRecCard(navController, it) },
                    onTrackClick = { section, track ->
                        YtmPlayback.playDualTrack(track, section.tracks, contextName = section.title)
                    },
                    onTrackMenu = { track -> menuSong = DualCatalogService.toSongsModel(track) },
                    onVideoClick = { YtmPlayback.playVideo(it) },
                )
            }
        } else if (service == "videos") {
            val videos = exploreState.videosAndLives
            if (videos.isEmpty()) {
                EmptyListHint("Клипы появятся после загрузки ленты YouTube Music")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(1),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomBarsSpace() + 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(videos, key = { it.videoId }) { clip ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressable(0.97f) { YtmPlayback.playVideo(clip) },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF1D2236)),
                            ) {
                                if (clip.thumbnailUrl.isNotBlank()) {
                                    GlideImage(
                                        transition = CrossFade,
                                        model = clip.thumbnailUrl,
                                        contentDescription = clip.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xBF0A0C12)),
                                ) {
                                    Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(22.dp))
                                }
                                ServiceCornerBadge(
                                    service = ServiceSource.YTM,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(8.dp),
                                )
                                if (clip.durationText.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(8.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xE00A0C12))
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(clip.durationText, color = OrpheusColors.TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                            Spacer(Modifier.height(7.dp))
                            Text(clip.title, color = OrpheusColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (clip.subtitle.isNotBlank()) {
                                Text(clip.subtitle, color = OrpheusColors.TextSecondary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        } else {
            val cards = if (service == "releases") exploreState.newReleases else emptyList()
            if (cards.isEmpty()) {
                EmptyListHint("Пока нет рекомендаций — потяните или обновите главную ленту")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomBarsSpace() + 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(cards, key = { "${it.service}:${it.uri.ifBlank { it.id }}" }) { card ->
                        HubRecCardTile(
                            card = card,
                            onClick = { YtmPlayback.openRecCard(navController, card) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Reusable categorized visual shelf list shared between [AllRecommendationsScreen] ("Все ›")
 * and Step 2 of [HubFeedEditorSheet] (where [headerAction] renders `+ Добавить` / `✓ В ленте`).
 */
@Composable
internal fun ServiceCatalogShelvesList(
    sections: List<DualRecSection>,
    service: String,
    homeState: com.music.spotui.data.repository.DualHomeState,
    onCardClick: (DualRecCard) -> Unit,
    onTrackClick: (DualRecSection, DualTrackItem) -> Unit,
    onVideoClick: (com.music.spotui.data.repository.VideoClipItem) -> Unit,
    onTrackMenu: ((DualTrackItem) -> Unit)? = null,
    headerAction: (@Composable (DualRecSection) -> Unit)? = null,
    topBanner: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val nearEnd by remember(sections.size, homeState.ytmContinuation) {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            service == "ytm" &&
                homeState.ytmContinuation != null &&
                !homeState.ytmLoadingMore &&
                sections.isNotEmpty() &&
                last >= sections.lastIndex - 1
        }
    }
    LaunchedEffect(nearEnd) {
        if (nearEnd) DualHomeRepository.loadMoreYtmHome()
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = bottomBarsSpace() + 16.dp),
        modifier = modifier.fillMaxSize(),
    ) {
        if (topBanner != null) {
            item(key = "catalog-top-banner") { topBanner() }
        }
        items(sections, key = { it.id }) { section ->
            CategorizedShelfBlock(
                section = section,
                headerAction = headerAction?.let { act -> { act(section) } },
                onCardClick = onCardClick,
                onTrackClick = { track -> onTrackClick(section, track) },
                onTrackMenu = onTrackMenu,
                onVideoClick = onVideoClick,
            )
        }
        if (service == "ytm" && homeState.ytmLoadingMore) {
            item(key = "ytm-loading-more") {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                ) {
                    CircularProgressIndicator(
                        color = OrpheusColors.TextSecondary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun CategorizedShelfBlock(
    section: DualRecSection,
    headerAction: (@Composable () -> Unit)? = null,
    onHeaderLongClick: (() -> Unit)? = null,
    onCardClick: (DualRecCard) -> Unit,
    onTrackClick: (DualTrackItem) -> Unit,
    onTrackMenu: ((DualTrackItem) -> Unit)? = null,
    onVideoClick: (com.music.spotui.data.repository.VideoClipItem) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        val headerModifier = Modifier
            .fillMaxWidth()
            .then(
                if (onHeaderLongClick != null) {
                    Modifier.combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                        onLongClick = onHeaderLongClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 10.dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = headerModifier,
        ) {
            Text(
                text = section.title,
                color = OrpheusColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 10.dp),
            )
            headerAction?.invoke()
        }
        val blocks = remember(section) { YtmNativeLogic.shelfRenderBlocks(section) }
        blocks.forEachIndexed { blockIdx, block ->
            if (blockIdx > 0) Spacer(Modifier.height(12.dp))
            when (block) {
                ShelfRenderBlock.VIDEOS_16_9 -> {
                    VideosShelf16x9(
                        videos = section.videos,
                        showCornerBadge = true,
                        cornerRadius = 14.dp,
                        onClick = onVideoClick,
                    )
                }
                ShelfRenderBlock.TRACKS_4ROW -> {
                    CompactFourRowTrackColumns(
                        tracks = section.tracks,
                        onTrackClick = onTrackClick,
                        onTrackMenu = onTrackMenu,
                    )
                }
                ShelfRenderBlock.CARDS -> {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(section.cards, key = { "${it.service}:${it.uri.ifBlank { it.id }}" }) { card ->
                            CategorizedCarouselCard(
                                title = card.title,
                                subtitle = card.subtitle,
                                coverUri = card.coverUri,
                                fallbackColorArgb = card.fallbackColorArgb,
                                service = card.service,
                                onClick = { onCardClick(card) },
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun CompactFourRowTrackColumns(
    tracks: List<DualTrackItem>,
    onTrackClick: (DualTrackItem) -> Unit,
    onTrackMenu: ((DualTrackItem) -> Unit)? = null,
) {
    val cols = remember(tracks) { YtmNativeLogic.quickPickColumns(tracks, rowsPerColumn = 4) }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(cols.size, key = { "col-$it" }) { cIdx ->
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.width(292.dp),
            ) {
                cols[cIdx].forEach { t ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .pressable(0.97f) { onTrackClick(t) }
                            .padding(vertical = 3.dp, horizontal = 2.dp),
                    ) {
                        DualCoverBox(
                            coverUri = t.coverUri,
                            fallbackColorArgb = 0xFF1F2333L,
                            fallbackTitle = t.title,
                            cornerRadius = 8.dp,
                            modifier = Modifier.size(44.dp),
                            badge = { ServiceCornerBadge(t.service) },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = t.title,
                                color = OrpheusColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (t.artist.isNotBlank()) {
                                Text(
                                    text = t.artist,
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.content_description_context_menu),
                            tint = OrpheusColors.TextMuted,
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .then(
                                    if (onTrackMenu != null) Modifier.clickable { onTrackMenu(t) }
                                    else Modifier,
                                )
                                .padding(6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CategorizedCarouselCard(
    title: String,
    subtitle: String,
    coverUri: String,
    fallbackColorArgb: Long,
    service: ServiceSource,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(132.dp)
            .pressable(0.97f, onClick = onClick),
    ) {
        DualCoverBox(
            coverUri = coverUri,
            fallbackColorArgb = fallbackColorArgb,
            fallbackTitle = title,
            cornerRadius = 14.dp,
            modifier = Modifier.size(132.dp),
            badge = { ServiceCornerBadge(service) },
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = title,
            color = OrpheusColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                color = OrpheusColors.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EmptyListHint(text: String) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
    ) {
        Text(
            text = text,
            color = OrpheusColors.TextSecondary,
            fontSize = 13.5.sp,
        )
    }
}
