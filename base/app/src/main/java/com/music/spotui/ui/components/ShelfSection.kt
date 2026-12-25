package com.music.spotui.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.ShelfLayoutKind
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.ui.screens.WarmRowCovers
import com.music.spotui.ui.theme.OrpheusColors

/**
 * Visual presentation preset for [ShelfSection], separating Orpheus Hub styling
 * from native YouTube Music styling without duplicating Compose layout trees.
 */
enum class ShelfStyle(internal val config: ShelfStyleConfig) {
    HUB(
        ShelfStyleConfig(
            headerTopPadding = 16.dp,
            headerBottomPadding = 10.dp,
            headerTitleColor = OrpheusColors.TextPrimary,
            headerFontSize = 17.sp,
            headerLetterSpacing = (-0.2).sp,
            sectionBottomPadding = 6.dp,
            cardCornerRadius = 14.dp,
            circularArtistCards = true,
            showCornerBadge = true,
            titleColor = OrpheusColors.TextPrimary,
            subtitleColor = OrpheusColors.TextSecondary,
            videoCornerRadius = 14.dp,
            usePagerForTracks = false,
            trackRowSpacing = 6.dp,
            trackItemCornerRadius = 10.dp,
            trackItemVerticalPadding = 3.dp,
            trackItemHorizontalPadding = 2.dp,
            trackItemGap = 10.dp,
            trackCoverSize = 44.dp,
            trackCoverCornerRadius = 8.dp,
            trackFallbackColorArgb = 0xFF1F2333L,
            trackTitleSize = 13.sp,
            trackArtistSize = 11.sp,
            pressScaleTracks = true,
            showDownloadBadge = false,
            menuTint = OrpheusColors.TextMuted,
            menuIconBoxSize = 48.dp,
            menuIconPadding = 14.dp,
        ),
    ),
    YTM_NATIVE(
        ShelfStyleConfig(
            headerTopPadding = 22.dp,
            headerBottomPadding = 12.dp,
            headerTitleColor = Color.White,
            headerFontSize = 18.sp,
            headerLetterSpacing = TextUnit.Unspecified,
            sectionBottomPadding = 0.dp,
            cardCornerRadius = 8.dp,
            circularArtistCards = true,
            showCornerBadge = false,
            titleColor = Color.White,
            subtitleColor = Color(0xFFAAAAAA),
            videoCornerRadius = 8.dp,
            usePagerForTracks = true,
            trackRowSpacing = 4.dp,
            trackItemCornerRadius = 6.dp,
            trackItemVerticalPadding = 5.dp,
            trackItemHorizontalPadding = 0.dp,
            trackItemGap = 12.dp,
            trackCoverSize = 48.dp,
            trackCoverCornerRadius = 4.dp,
            trackFallbackColorArgb = 0xFF20222EL,
            trackTitleSize = 14.sp,
            trackArtistSize = 12.sp,
            pressScaleTracks = false,
            showDownloadBadge = true,
            menuTint = Color(0xFFAAAAAA),
            menuIconBoxSize = 28.dp,
            menuIconPadding = 4.dp,
        ),
    ),
}

internal data class ShelfStyleConfig(
    val headerTopPadding: Dp,
    val headerBottomPadding: Dp,
    val headerTitleColor: Color,
    val headerFontSize: TextUnit,
    val headerLetterSpacing: TextUnit,
    val sectionBottomPadding: Dp,
    val cardCornerRadius: Dp,
    val circularArtistCards: Boolean,
    val showCornerBadge: Boolean,
    val titleColor: Color,
    val subtitleColor: Color,
    val videoCornerRadius: Dp,
    val usePagerForTracks: Boolean,
    val trackRowSpacing: Dp,
    val trackItemCornerRadius: Dp,
    val trackItemVerticalPadding: Dp,
    val trackItemHorizontalPadding: Dp,
    val trackItemGap: Dp,
    val trackCoverSize: Dp,
    val trackCoverCornerRadius: Dp,
    val trackFallbackColorArgb: Long,
    val trackTitleSize: TextUnit,
    val trackArtistSize: TextUnit,
    val pressScaleTracks: Boolean,
    val showDownloadBadge: Boolean,
    val menuTint: Color,
    val menuIconBoxSize: Dp,
    val menuIconPadding: Dp,
)

internal sealed interface ShelfBlock {
    data class Cards(val items: List<DualRecCard>) : ShelfBlock
    data class TrackColumns(
        val columns: List<List<DualTrackItem>>,
        val allTracks: List<DualTrackItem>,
    ) : ShelfBlock
    data class Videos(val items: List<VideoClipItem>) : ShelfBlock
}

internal fun hasMixedServices(services: Iterable<ServiceSource>): Boolean {
    var first: ServiceSource? = null
    for (service in services) {
        if (first == null) {
            first = service
        } else if (first != service) {
            return true
        }
    }
    return false
}

internal fun shouldShowBlockCornerBadge(style: ShelfStyle, block: ShelfBlock): Boolean {
    if (!style.config.showCornerBadge) return false
    return when (block) {
        is ShelfBlock.Cards -> hasMixedServices(block.items.map { it.service })
        is ShelfBlock.TrackColumns -> hasMixedServices(block.allTracks.map { it.service })
        is ShelfBlock.Videos -> hasMixedServices(block.items.map { it.service })
    }
}

internal fun shelfSecondaryBlockTitle(block: ShelfBlock): String? = when (block) {
    is ShelfBlock.Videos -> "Видеоклипы"
    is ShelfBlock.TrackColumns -> "Треки"
    is ShelfBlock.Cards -> null
}

/**
 * Resolves a [DualRecSection] into ordered, non-empty UI [ShelfBlock]s according to [DualRecSection.layoutKind],
 * pre-chunking 4-row track columns so renderers consume ready presentation blocks.
 */
internal fun buildShelfBlocks(
    section: DualRecSection,
    rowsPerTrackColumn: Int = 4,
): List<ShelfBlock> {
    val cardsBlock = section.cards.takeIf { it.isNotEmpty() }?.let(ShelfBlock::Cards)
    val tracksBlock = section.tracks.takeIf { it.isNotEmpty() }?.let { tracks ->
        ShelfBlock.TrackColumns(
            columns = tracks.chunked(rowsPerTrackColumn.coerceAtLeast(1)),
            allTracks = tracks,
        )
    }
    val videosBlock = section.videos.takeIf { it.isNotEmpty() }?.let(ShelfBlock::Videos)

    return when (section.layoutKind) {
        ShelfLayoutKind.VIDEOS_16_9 -> listOfNotNull(videosBlock, cardsBlock, tracksBlock).take(1)
        ShelfLayoutKind.TRACKS_4ROW -> listOfNotNull(tracksBlock, cardsBlock, videosBlock).take(1)
        ShelfLayoutKind.CARDS -> listOfNotNull(cardsBlock, tracksBlock, videosBlock).take(1)
        ShelfLayoutKind.MIXED -> buildList {
            cardsBlock?.let(::add)
            if (videosBlock != null) add(videosBlock) else tracksBlock?.let(::add)
        }
    }
}

/**
 * Unified, style-parameterized recommendation shelf rendering header, cards carousel,
 * 4-row track columns (carousel or pager), and 16:9 video clips with unified track menu wiring.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfSection(
    section: DualRecSection,
    style: ShelfStyle,
    modifier: Modifier = Modifier,
    headerAction: (@Composable () -> Unit)? = null,
    onHeaderLongClick: (() -> Unit)? = null,
    onCardClick: (DualRecCard) -> Unit = {},
    onTrackClick: (DualTrackItem) -> Unit = {},
    onTrackMenu: ((DualTrackItem) -> Unit)? = null,
    onVideoClick: (VideoClipItem) -> Unit = {},
) {
    val config = style.config
    val blocks = remember(section) { buildShelfBlocks(section) }
    if (blocks.isEmpty()) return

    Column(modifier = modifier.fillMaxWidth()) {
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
            .padding(
                start = 20.dp,
                end = 20.dp,
                top = config.headerTopPadding,
                bottom = config.headerBottomPadding,
            )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = headerModifier,
        ) {
            Text(
                text = section.title.ifBlank {
                    if (section.layoutKind == ShelfLayoutKind.VIDEOS_16_9 || blocks.firstOrNull() is ShelfBlock.Videos) {
                        "Видеоклипы для вас"
                    } else {
                        "Подборки"
                    }
                },
                color = config.headerTitleColor,
                fontSize = config.headerFontSize,
                fontWeight = FontWeight.Bold,
                letterSpacing = config.headerLetterSpacing,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = if (headerAction != null) 10.dp else 0.dp),
            )
            headerAction?.invoke()
        }

        blocks.forEachIndexed { idx, block ->
            if (idx > 0) {
                val secondaryTitle = shelfSecondaryBlockTitle(block)
                if (secondaryTitle != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = 20.dp,
                                end = 20.dp,
                                top = config.headerTopPadding,
                                bottom = config.headerBottomPadding,
                            ),
                    ) {
                        Text(
                            text = secondaryTitle,
                            color = config.headerTitleColor,
                            fontSize = config.headerFontSize,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = config.headerLetterSpacing,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = if (headerAction != null) 10.dp else 0.dp),
                        )
                        headerAction?.invoke()
                    }
                } else {
                    Spacer(Modifier.height(12.dp))
                }
            }
            val showBadge = shouldShowBlockCornerBadge(style, block)
            when (block) {
                is ShelfBlock.Videos -> VideosShelf16x9(
                    videos = block.items,
                    showCornerBadge = showBadge,
                    cornerRadius = config.videoCornerRadius,
                    onClick = onVideoClick,
                )
                is ShelfBlock.TrackColumns -> ShelfTrackColumns(
                    columns = block.columns,
                    style = style,
                    showCornerBadge = showBadge,
                    onTrackClick = onTrackClick,
                    onTrackMenu = onTrackMenu,
                )
                is ShelfBlock.Cards -> ShelfCardsRow(
                    cards = block.items,
                    style = style,
                    showCornerBadge = showBadge,
                    onCardClick = onCardClick,
                )
            }
        }

        if (config.sectionBottomPadding > 0.dp) {
            Spacer(Modifier.height(config.sectionBottomPadding))
        }
    }
}

@Composable
internal fun ShelfHeaderActionText(
    label: String,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        color = OrpheusColors.TextSecondary,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

/** Item key of a card tile in the shelf carousels; shared with their cover preloader. */
internal fun shelfCardItemKey(idx: Int, card: DualRecCard): String =
    "$idx:${card.service}:${card.kind}:${card.uri.ifBlank { card.id }}"

/**
 * Cover URLs of card tiles exactly as `DualCoverBox` resolves them for [SHELF_CARD_COVER_SIZE]
 * (shelf carousels and "New releases"), a `null` slot for a card without a cover.
 */
internal fun shelfCardCoverUrls(cards: List<DualRecCard>): List<String?> =
    cards.map { card -> resolveCoverCardUrl(card.coverUri).takeIf { it.isNotBlank() } }

/** Item key of a "New releases" tile; shared with its cover preloader. */
internal fun releaseCardItemKey(card: DualRecCard): String = "${card.service}:${card.uri.ifBlank { card.id }}"

@Composable
internal fun ShelfCardsRow(
    cards: List<DualRecCard>,
    style: ShelfStyle,
    showCornerBadge: Boolean = style.config.showCornerBadge && hasMixedServices(cards.map { it.service }),
    onCardClick: (DualRecCard) -> Unit,
) {
    val rowState = rememberLazyListState()
    val keys = remember(cards) { cards.mapIndexed { idx, card -> shelfCardItemKey(idx, card) } }
    val coverUrls = remember(cards) { shelfCardCoverUrls(cards) }
    val coverSizePx = with(LocalDensity.current) { SHELF_CARD_COVER_SIZE.roundToPx() }
    WarmRowCovers(rowState, keys, coverUrls, coverSizePx)
    LazyRow(
        state = rowState,
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(
            items = cards,
            key = { idx, it -> shelfCardItemKey(idx, it) },
        ) { _, card ->
            ShelfCardTile(
                card = card,
                style = style,
                showCornerBadge = showCornerBadge,
                onClick = { onCardClick(card) },
            )
        }
    }
}

@Composable
internal fun ShelfCardTile(
    card: DualRecCard,
    style: ShelfStyle,
    showCornerBadge: Boolean = style.config.showCornerBadge,
    onClick: () -> Unit,
) {
    val config = style.config
    val isArtist = config.circularArtistCards && card.kind == MediaKind.ARTIST
    val align = if (isArtist) Alignment.CenterHorizontally else Alignment.Start
    val textAlign = if (isArtist) TextAlign.Center else TextAlign.Start
    val corner = if (isArtist) 66.dp else config.cardCornerRadius

    Column(
        horizontalAlignment = align,
        modifier = Modifier
            .width(132.dp)
            .pressable(0.97f, onClick = onClick),
    ) {
        Box(modifier = Modifier.size(132.dp)) {
            DualCoverBox(
                coverUri = card.coverUri,
                fallbackColorArgb = card.fallbackColorArgb,
                fallbackTitle = card.title,
                cornerRadius = corner,
                modifier = Modifier.fillMaxSize(),
                badge = if (showCornerBadge && !isArtist) {
                    { ServiceCornerBadge(card.service) }
                } else {
                    null
                },
            )
            if (showCornerBadge && isArtist) {
                ServiceCornerBadge(
                    service = card.service,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp),
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = card.title,
            color = config.titleColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        if (card.subtitle.isNotBlank()) {
            Text(
                text = card.subtitle,
                color = config.subtitleColor,
                fontSize = 11.sp,
                textAlign = textAlign,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ShelfTrackColumns(
    columns: List<List<DualTrackItem>>,
    style: ShelfStyle,
    showCornerBadge: Boolean,
    onTrackClick: (DualTrackItem) -> Unit,
    onTrackMenu: ((DualTrackItem) -> Unit)?,
) {
    val config = style.config

    @Composable
    fun ColumnItems(tracks: List<DualTrackItem>, modifier: Modifier) {
        Column(
            verticalArrangement = Arrangement.spacedBy(config.trackRowSpacing),
            modifier = modifier,
        ) {
            tracks.forEach { track ->
                ShelfTrackRow(
                    track = track,
                    style = style,
                    showCornerBadge = showCornerBadge,
                    onClick = { onTrackClick(track) },
                    onMenu = onTrackMenu?.let { cb -> { cb(track) } },
                )
            }
        }
    }

    if (config.usePagerForTracks) {
        val pagerState = rememberPagerState(pageCount = { columns.size })
        HorizontalPager(
            state = pagerState,
            contentPadding = PaddingValues(
                start = 20.dp,
                end = if (columns.size > 1) 42.dp else 20.dp,
            ),
            pageSpacing = 14.dp,
            modifier = Modifier.fillMaxWidth(),
        ) { pageIdx ->
            ColumnItems(columns[pageIdx], Modifier.fillMaxWidth())
        }
    } else {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(columns.size, key = { "col-$it" }) { cIdx ->
                ColumnItems(columns[cIdx], Modifier.width(292.dp))
            }
        }
    }
}

@Composable
internal fun ShelfTrackRow(
    track: DualTrackItem,
    style: ShelfStyle,
    showCornerBadge: Boolean = style.config.showCornerBadge,
    onClick: () -> Unit,
    onMenu: (() -> Unit)?,
) {
    val config = style.config
    val clickModifier = if (config.pressScaleTracks) {
        Modifier.pressable(0.97f, onClick = onClick)
    } else {
        Modifier.clickable(onClick = onClick)
    }

    val rowContent: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(config.trackItemGap),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(config.trackItemCornerRadius))
                .then(clickModifier)
                .padding(
                    vertical = config.trackItemVerticalPadding,
                    horizontal = config.trackItemHorizontalPadding,
                ),
        ) {
            DualCoverBox(
                coverUri = track.coverUri,
                fallbackColorArgb = config.trackFallbackColorArgb,
                fallbackTitle = track.title,
                cornerRadius = config.trackCoverCornerRadius,
                modifier = Modifier.size(config.trackCoverSize),
                badge = if (showCornerBadge) {
                    { ServiceCornerBadge(track.service) }
                } else {
                    null
                },
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = config.titleColor,
                    fontSize = config.trackTitleSize,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (track.artist.isNotBlank()) {
                    Text(
                        text = track.artist,
                        color = config.subtitleColor,
                        fontSize = config.trackArtistSize,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (config.showDownloadBadge && OfflineStore.isDownloaded(DualCatalogService.toSongsModel(track))) {
                DownloadBadge(OfflineStatus.Done, size = 14.dp)
            }
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.content_description_context_menu),
                tint = config.menuTint,
                modifier = Modifier
                    .size(config.menuIconBoxSize)
                    .clip(CircleShape)
                    .then(
                        if (onMenu != null) Modifier.clickable(onClick = onMenu) else Modifier,
                    )
                    .padding(config.menuIconPadding),
            )
        }
    }

    if (style == ShelfStyle.HUB) {
        val song = remember(track) { DualCatalogService.toSongsModel(track) }
        SwipeToQueue(
            song = song,
            rightOnly = true,
            rowBackground = OrpheusColors.Background,
        ) {
            rowContent()
        }
    } else {
        rowContent()
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun VideosShelf16x9(
    videos: List<VideoClipItem>,
    showCornerBadge: Boolean,
    cornerRadius: Dp,
    leadingSlot: (@Composable () -> Unit)? = null,
    onClick: (VideoClipItem) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leadingSlot != null) {
            item(key = "videos-leading-slot") {
                leadingSlot()
            }
        }
        itemsIndexed(
            items = videos,
            key = { idx, it -> "$idx:${it.videoId}" },
        ) { _, clip ->
            Column(
                modifier = Modifier
                    .width(214.dp)
                    .pressable(0.97f) { onClick(clip) },
            ) {
                Box(
                    modifier = Modifier
                        .width(214.dp)
                        .height(120.dp)
                        .clip(RoundedCornerShape(cornerRadius))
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
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(0xBF0A0C12)),
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    if (showCornerBadge) {
                        ServiceCornerBadge(
                            service = clip.service,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(8.dp),
                        )
                    }
                    if (clip.durationText.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xE00A0C12))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = clip.durationText,
                                color = OrpheusColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    text = clip.title,
                    color = OrpheusColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (clip.subtitle.isNotBlank()) {
                    Text(
                        text = clip.subtitle,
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
