package com.music.spotui.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.CollageStyle
import com.music.spotui.data.preferences.CollageStylePref
import com.music.spotui.data.preferences.SingleCoverStyle
import com.music.spotui.data.preferences.SingleCoverStylePref
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.headerTint

/**
 * Header rendered ONLY when viewing playlists, albums, or «Любимые треки» inside Orpheus Hub (`AppMode.HUB`).
 *
 * - Playlists/albums with an original single cover (`shouldUseSingleCoverHero`) render sharp unblurred
 *   artwork in either [SingleCoverStyle.FULL_BLEED] (Variant B default) or [SingleCoverStyle.CENTERED] (Variant A).
 * - «Любимые треки» and auto-mosaic lists render the 3 seamless blurred collage layouts (`MOSAIC_5` / `GALLERY_6` / `CLASSIC_3`).
 * - Top bar holds Back on the left and `SERVICE · KIND` pill on the right.
 * - Single-row compact action bar holds circular Play (`▶` only), download/check (`↓` / `✓`),
 *   Variant 1 delete-downloads trash (`#2B141A` + `#FF5C77`), adaptive optional tools (`+`, `♥`, `🔍`, `⋮`),
 *   and `Онлайн | Офлайн` on the right.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HubCinemaPlaylistHeader(
    state: ContextHeaderState,
    actions: ContextHeaderActions,
) {
    val page = state.page
    val isYtm = state.isYtm
    val isDownloads = page.type == "downloads"
    val service = if (isYtm) ServiceSource.YTM else ServiceSource.SPOTIFY
    val kindLabel = when {
        isDownloads -> "ОФЛАЙН"
        state.isLiked -> "ИЗБРАННОЕ"
        page.type == "album" -> "АЛЬБОМ"
        else -> "ПЛЕЙЛИСТ"
    }
    val svcLabel = when {
        isDownloads -> "ORPHEUS"
        isYtm -> "YT MUSIC"
        else -> "SPOTIFY"
    }
    val useSingleHero = remember(page.uri, page.type, page.coverUri) {
        shouldUseSingleCoverHero(page)
    }

    if (useSingleHero) {
        val heroCoverUrl = remember(page.coverUri) { resolveHeroSingleCoverUrl(page.coverUri) }
        when (SingleCoverStylePref.style) {
            SingleCoverStyle.FULL_BLEED -> HubSingleFullBleedHeader(
                state = state,
                actions = actions,
                service = service,
                svcLabel = svcLabel,
                kindLabel = kindLabel,
                heroCoverUrl = heroCoverUrl,
            )
            SingleCoverStyle.CENTERED -> HubSingleCenteredHeader(
                state = state,
                actions = actions,
                service = service,
                svcLabel = svcLabel,
                kindLabel = kindLabel,
                heroCoverUrl = heroCoverUrl,
            )
        }
    } else {
        HubCollageCinemaHeader(
            state = state,
            actions = actions,
            service = service,
            svcLabel = svcLabel,
            kindLabel = kindLabel,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HubSingleFullBleedHeader(
    state: ContextHeaderState,
    actions: ContextHeaderActions,
    service: ServiceSource,
    svcLabel: String,
    kindLabel: String,
    heroCoverUrl: String,
) {
    val page = state.page
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(OrpheusColors.Background),
    ) {
        // Sharp, unblurred edge-to-edge hero cover with smooth top protection and multi-stop dark bottom scrim
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(396.dp),
        ) {
            GlideImage(
                transition = CrossFade,
                model = heroCoverUrl,
                contentDescription = page.name,
                contentScale = ContentScale.Crop,
                failure = placeholder(R.drawable.placeholder),
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x8A0A090E),
                            0.22f to Color(0x140A090E),
                            0.48f to Color(0x470A090E),
                            0.74f to Color(0xD10A090E),
                            0.92f to Color(0xF50A090E),
                            1.0f to OrpheusColors.Background,
                        ),
                    ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            HubHeaderTopBar(
                service = service,
                svcLabel = svcLabel,
                kindLabel = kindLabel,
                onBack = actions.onBack,
            )

            Spacer(Modifier.height(148.dp))

            HubTitleAndMeta(
                page = page,
                trackCount = state.trackCount,
                downloadedCount = state.downloadedCount,
                titleSizeSp = 28,
            )

            Spacer(Modifier.height(14.dp))

            HubCompactActionBar(state = state, actions = actions)

            Spacer(Modifier.height(10.dp))
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HubSingleCenteredHeader(
    state: ContextHeaderState,
    actions: ContextHeaderActions,
    service: ServiceSource,
    svcLabel: String,
    kindLabel: String,
    heroCoverUrl: String,
) {
    val page = state.page
    val tintedTop = headerTint(state.tint, 0.36f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(OrpheusColors.Background)
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to tintedTop,
                        0.58f to tintedTop.copy(alpha = 0.28f),
                        1.0f to OrpheusColors.Background,
                    ),
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(state.tint.copy(alpha = 0.22f), Color.Transparent),
                        center = Offset(size.width * 0.5f, size.height * 0.36f),
                        radius = size.maxDimension * 0.55f,
                    ),
                )
                drawRect(
                    brush = Brush.verticalGradient(
                        0.76f to Color.Transparent,
                        1.0f to OrpheusColors.Background,
                    ),
                )
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            HubHeaderTopBar(
                service = service,
                svcLabel = svcLabel,
                kindLabel = kindLabel,
                onBack = actions.onBack,
            )

            Spacer(Modifier.height(16.dp))

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth(),
            ) {
                GlideImage(
                    transition = CrossFade,
                    model = heroCoverUrl,
                    contentDescription = page.name,
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    modifier = Modifier
                        .size(196.dp)
                        .shadow(20.dp, RoundedCornerShape(14.dp))
                        .clip(RoundedCornerShape(14.dp)),
                )
            }

            Spacer(Modifier.height(18.dp))

            HubTitleAndMeta(
                page = page,
                trackCount = state.trackCount,
                downloadedCount = state.downloadedCount,
                titleSizeSp = 26,
            )

            Spacer(Modifier.height(14.dp))

            HubCompactActionBar(state = state, actions = actions)

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun HubCollageCinemaHeader(
    state: ContextHeaderState,
    actions: ContextHeaderActions,
    service: ServiceSource,
    svcLabel: String,
    kindLabel: String,
) {
    val page = state.page
    val collageStyle = CollageStylePref.style
    val targetCovers = when (collageStyle) {
        CollageStyle.MOSAIC_5 -> 5
        CollageStyle.GALLERY_6 -> 6
        CollageStyle.CLASSIC_3 -> 3
    }
    val backdropCovers = remember(page.uri, page.coverUri, page.tracks, targetCovers) {
        selectCinemaBackdropCovers(page.coverUri, page.tracks, targetCount = targetCovers)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(OrpheusColors.Background),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(344.dp)
                .clip(RoundedCornerShape(0.dp)),
        ) {
            if (backdropCovers.isNotEmpty()) {
                val blurMod = if (Build.VERSION.SDK_INT >= 31) Modifier.blur(CINEMA_BACKDROP_BLUR_DP.dp) else Modifier
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(cinemaBackdropAlpha(Build.VERSION.SDK_INT))
                        .then(blurMod),
                ) {
                    when (collageStyle) {
                        CollageStyle.MOSAIC_5 -> Mosaic5Backdrop(backdropCovers)
                        CollageStyle.GALLERY_6 -> Gallery6Backdrop(backdropCovers)
                        CollageStyle.CLASSIC_3 -> Classic3Backdrop(backdropCovers)
                    }
                }
            }

            // Coral radial wash drawn BEFORE the vertical scrim so the bottom dissolves into #0A090E with zero seam
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(OrpheusColors.AccentCoral.copy(alpha = 0.16f), Color.Transparent),
                                center = Offset(size.width * 0.5f, size.height * 0.62f),
                                radius = size.maxDimension * 0.62f,
                            ),
                        )
                    }
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x520A090E),
                            0.46f to Color(0xBF0A090E),
                            0.84f to Color(0xF20A090E),
                            0.96f to Color(0xFC0A090E),
                            1.0f to OrpheusColors.Background,
                        ),
                    ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            HubHeaderTopBar(
                service = service,
                svcLabel = svcLabel,
                kindLabel = kindLabel,
                onBack = actions.onBack,
            )

            Spacer(Modifier.height(92.dp))

            HubTitleAndMeta(
                page = page,
                trackCount = state.trackCount,
                downloadedCount = state.downloadedCount,
                titleSizeSp = 30,
            )

            Spacer(Modifier.height(16.dp))

            HubCompactActionBar(state = state, actions = actions)

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun HubHeaderTopBar(
    service: ServiceSource,
    svcLabel: String,
    kindLabel: String,
    onBack: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .wideClickable { onBack() }
                .size(38.dp)
                .clip(CircleShape)
                .background(Color(0xA80B0E17))
                .border(1.dp, Color(0x28FFFFFF), CircleShape),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.accessibility_navigate_back),
                tint = OrpheusColors.TextPrimary,
                modifier = Modifier.size(20.dp),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xB30B0E17))
                .border(1.dp, Color(0x24FFFFFF), RoundedCornerShape(14.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            ServiceInlineIcon(service = service, size = 15.dp)
            Text(
                text = "$svcLabel · $kindLabel",
                color = OrpheusColors.TextPrimary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun HubTitleAndMeta(
    page: ContextPageModel,
    trackCount: Int,
    downloadedCount: Int,
    titleSizeSp: Int,
) {
    Text(
        text = page.name,
        color = OrpheusColors.TextPrimary,
        fontSize = titleSizeSp.sp,
        lineHeight = (titleSizeSp + 4).sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )

    val metaLine = remember(page.ownerName, page.type, page.metaLine, trackCount, downloadedCount) {
        buildHubMetaLine(page, trackCount, downloadedCount)
    }
    if (metaLine.isNotBlank()) {
        Spacer(Modifier.height(5.dp))
        Text(
            text = metaLine,
            color = OrpheusColors.TextSecondary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    if (page.description.isNotBlank()) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = page.description,
            color = OrpheusColors.TextSecondary.copy(alpha = 0.85f),
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Compact single-row Hub action bar (Frame 11):
 * Circular Play (`▶` icon only) + Download (`↓` / `#11261C`+`#4ADE80` `✓`)
 * + Variant 1 Delete (`#2B141A` + `#FF5C77` `🗑`) + optional `+`, `♥`, `🔍`, `⋮`
 * + right-aligned `Онлайн | Офлайн` pill. Adaptively sizes buttons so 360–390 dp never overflows.
 */
@Composable
private fun HubCompactActionBar(
    state: ContextHeaderState,
    actions: ContextHeaderActions,
) {
    val toolCount = 1 +
        (if (state.showDeleteDownloads) 1 else 0) +
        (if (state.canAddSongs) 1 else 0) +
        (if (state.showSaveHeart) 1 else 0) +
        (if (state.canSearch) 1 else 0) +
        (if (state.showMoreMenu) 1 else 0)

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val sizing = remember(maxWidth.value, toolCount) {
            computeHubActionBarSizing(availableWidthDp = maxWidth.value, toolCount = toolCount)
        }
        val playSize = sizing.playSizeDp.dp
        val toolSize = sizing.toolSizeDp.dp
        val playTouchExpand = computeHubTouchExpandDp(sizing.playSizeDp).dp
        val toolTouchExpand = computeHubTouchExpandDp(sizing.toolSizeDp).dp
        val gap = sizing.gapDp.dp
        val iconSize = (sizing.toolSizeDp * 0.54f).dp

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            // Circular Play CTA (icon ONLY, 42–44 dp, >= 48 dp hit target)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .widePressable(
                        horizontal = playTouchExpand,
                        vertical = playTouchExpand,
                        pressedScale = 0.92f,
                        onClick = actions.onPlayPause,
                    )
                    .size(playSize)
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(OrpheusColors.AccentCoral),
            ) {
                PlayPauseIcon(
                    playing = state.playingThisContext,
                    contentDescription = if (state.playingThisContext) {
                        stringResource(R.string.content_description_pause_button)
                    } else {
                        stringResource(R.string.content_description_play_button)
                    },
                    tint = Color.White,
                    modifier = Modifier.size(if (sizing.playSizeDp >= 44) 18.dp else 17.dp),
                )
            }

            if (state.showSaveHeart) {
                Spacer(Modifier.width(gap + 2.dp))
                HubToolCircleButton(
                    size = toolSize,
                    touchExpand = toolTouchExpand,
                    active = state.isSaved,
                    onClick = actions.onSaveClick,
                ) {
                    HeartGlyph(
                        color = if (state.isSaved) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                        modifier = Modifier.size(iconSize * 0.9f),
                    )
                }
            }

            val isDownloads = state.page.type == "downloads"
            if (isDownloads) {
                Spacer(Modifier.width(gap + 2.dp))
                HubToolCircleButton(
                    size = toolSize,
                    touchExpand = toolTouchExpand,
                    onClick = actions.onShuffleClick,
                ) {
                    Icon(
                        imageVector = Icons.Default.Shuffle,
                        contentDescription = stringResource(R.string.play_mode_item_shuffle_title),
                        tint = OrpheusColors.TextPrimary,
                        modifier = Modifier.size(iconSize),
                    )
                }
            } else {
                Spacer(Modifier.width(if (state.showSaveHeart) gap else gap + 2.dp))

                // Download pill with live X/Y counter (↓ or green ✓ in #11261C with #4ADE80)
                HubDownloadCircleButton(
                    busy = state.downloadBusy,
                    downloadedCount = state.downloadedCount,
                    totalDownloadable = state.totalDownloadable,
                    listKeptOffline = state.listKeptOffline,
                    completeSnapshot = state.page.complete,
                    size = toolSize,
                    touchExpand = toolTouchExpand,
                    iconSize = iconSize,
                    onClick = actions.onDownloadClick,
                )
            }

            // Variant 1 Delete-Downloads button immediately after ✓ (#2B141A fill, #FF5C77 0.42 border & icon)
            if (state.showDeleteDownloads) {
                Spacer(Modifier.width(gap))
                HubDeleteCircleButton(
                    size = toolSize,
                    touchExpand = toolTouchExpand,
                    iconSize = iconSize,
                    onClick = actions.onDeleteDownloadsClick,
                )
            }

            if (state.canAddSongs) {
                Spacer(Modifier.width(gap))
                HubToolCircleButton(
                    size = toolSize,
                    touchExpand = toolTouchExpand,
                    onClick = actions.onAddSongsClick,
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.add_songs_title),
                        tint = OrpheusColors.TextPrimary,
                        modifier = Modifier.size(iconSize),
                    )
                }
            }

            if (state.canSearch) {
                Spacer(Modifier.width(gap))
                HubToolCircleButton(
                    size = toolSize,
                    touchExpand = toolTouchExpand,
                    active = state.searchActive,
                    highContrastActive = true,
                    onClick = actions.onSearchClick,
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = stringResource(R.string.find_in_context_edit_text_playlist_hint),
                        tint = if (state.searchActive) Color(0xFF09090B) else OrpheusColors.TextPrimary,
                        modifier = Modifier.size(iconSize),
                    )
                }
            }

            if (state.showMoreMenu) {
                Spacer(Modifier.width(gap))
                HubToolCircleButton(
                    size = toolSize,
                    touchExpand = toolTouchExpand,
                    onClick = actions.onMoreClick,
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.content_description_context_menu),
                        tint = OrpheusColors.TextSecondary,
                        modifier = Modifier.size(iconSize),
                    )
                }
            }

            if (state.page.type == "downloads") {
                Spacer(Modifier.weight(1f))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(30.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(HUB_TOOL_BG)
                        .border(1.dp, HUB_TOOL_BORDER, RoundedCornerShape(15.dp))
                        .padding(horizontal = 10.dp),
                ) {
                    Text(
                        text = "Новые ↓",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            } else if (state.showModePill) {
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(4.dp))
                PlaylistModePill(
                    preferOffline = state.preferOffline,
                    onlineAvailable = state.onlineAvailable,
                    useSoftMatte = true,
                    compact = true,
                    tabHorizontalPadding = sizing.pillHorizontalPadDp.dp,
                    onSelect = actions.onToggleOffline,
                )
            }
        }
    }
}

@Composable
private fun HubDownloadCircleButton(
    busy: Boolean,
    downloadedCount: Int,
    totalDownloadable: Int,
    listKeptOffline: Boolean,
    completeSnapshot: Boolean,
    size: Dp,
    touchExpand: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
) {
    val visual = hubDownloadVisualState(busy, downloadedCount, totalDownloadable, listKeptOffline, completeSnapshot)
    val bgColor = when (visual) {
        HubDownloadVisualState.DOWNLOADED -> HUB_DOWNLOADED_BG
        HubDownloadVisualState.BUSY, HubDownloadVisualState.IDLE -> HUB_TOOL_BG
    }
    val borderColor = when (visual) {
        HubDownloadVisualState.DOWNLOADED -> HUB_DOWNLOADED_GREEN.copy(alpha = 0.42f)
        HubDownloadVisualState.BUSY -> HUB_DOWNLOADED_GREEN.copy(alpha = 0.35f)
        HubDownloadVisualState.IDLE -> HUB_TOOL_BORDER
    }

    // Keep a fixed circular footprint so Delete and Search buttons never shift horizontally when totals load.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .widePressable(horizontal = touchExpand, vertical = touchExpand, pressedScale = 0.92f, onClick = onClick)
            .size(size)
            .clip(CircleShape)
            .background(bgColor)
            .border(1.dp, borderColor, CircleShape),
    ) {
        when (visual) {
            HubDownloadVisualState.BUSY -> {
                if (totalDownloadable > 0) {
                    CircularProgressIndicator(
                        progress = { (downloadedCount.toFloat() / totalDownloadable).coerceIn(0f, 1f) },
                        color = HUB_DOWNLOADED_GREEN,
                        trackColor = Color(0x33FFFFFF),
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(iconSize),
                    )
                } else {
                    CircularProgressIndicator(
                        color = HUB_DOWNLOADED_GREEN,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(iconSize),
                    )
                }
            }
            HubDownloadVisualState.DOWNLOADED -> {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = stringResource(R.string.download_badge_downloaded_content_description),
                    tint = HUB_DOWNLOADED_GREEN,
                    modifier = Modifier.size(iconSize),
                )
            }
            HubDownloadVisualState.IDLE -> {
                Icon(
                    imageVector = Icons.Default.ArrowDownward,
                    contentDescription = stringResource(R.string.context_menu_download),
                    tint = OrpheusColors.TextPrimary,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

@Composable
private fun HubDeleteCircleButton(
    size: Dp,
    touchExpand: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .widePressable(horizontal = touchExpand, vertical = touchExpand, pressedScale = 0.9f, onClick = onClick)
            .size(size)
            .clip(CircleShape)
            .background(HUB_TOOL_BG)
            .border(1.dp, HUB_TOOL_BORDER, CircleShape),
    ) {
        Icon(
            imageVector = Icons.Outlined.DeleteOutline,
            contentDescription = stringResource(R.string.context_menu_undownload),
            tint = HUB_DELETE_ICON,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun HubToolCircleButton(
    size: Dp,
    touchExpand: Dp,
    active: Boolean = false,
    highContrastActive: Boolean = false,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val bg = when {
        active && highContrastActive -> Color(0xFFF4F4F6)
        active -> OrpheusColors.AccentCoral.copy(alpha = 0.16f)
        else -> HUB_TOOL_BG
    }
    val border = when {
        active && highContrastActive -> Color.Transparent
        active -> OrpheusColors.AccentCoral.copy(alpha = 0.45f)
        else -> HUB_TOOL_BORDER
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .widePressable(horizontal = touchExpand, vertical = touchExpand, pressedScale = 0.9f, onClick = onClick)
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, border, CircleShape),
    ) {
        content()
    }
}

private val HUB_DOWNLOADED_BG = Color(0xFF11261C)
private val HUB_DOWNLOADED_GREEN = Color(0xFF4ADE80)
private val HUB_TOOL_BG = Color(0xFF181920)
private val HUB_TOOL_BORDER = Color(0x1AFFFFFF)
private val HUB_DELETE_ICON = Color(0xFFB5AEC0)

internal const val CINEMA_BACKDROP_BLUR_DP = 4
internal const val CINEMA_COVER_MIN_PX = 600
private val LOW_RES_WH_PATTERN = Regex("""=w(\d+)-h(\d+)""")
private val LOW_RES_S_PATTERN = Regex("""=s(\d+)""")

internal enum class HubDownloadVisualState { BUSY, DOWNLOADED, IDLE }

internal data class HubActionBarSizing(
    val playSizeDp: Int,
    val toolSizeDp: Int,
    val gapDp: Int,
    val pillHorizontalPadDp: Int,
)

/**
 * Pure predicate deciding whether a Hub context header should show an unblurred single original cover
 * instead of a multi-cover blurred collage.
 *
 * Returns `true` only when:
 * - the page is NOT «Любимые треки» / liked (`liked`, `liked-artist`, `liked-ytm`, `:collection*`), and
 * - the page itself carries an original `coverUri` that is NOT an auto-generated Spotify mosaic (`mosaic.scdn.co` / `spotify:mosaic:`).
 */
internal fun shouldUseSingleCoverHero(page: ContextPageModel): Boolean {
    if (page.type == "downloads" || page.type == "liked" || page.type == "liked-artist" || page.type == "liked-ytm") return false
    if (page.uri.contains(":collection", ignoreCase = true)) return false
    val raw = page.coverUri.trim()
    if (raw.isBlank()) return false
    if (raw.startsWith("spotify:mosaic:", ignoreCase = true)) return false
    val resolved = spotifyImageUrl(raw).orEmpty()
    if (resolved.isBlank()) return false
    if (resolved.contains("mosaic.scdn.co", ignoreCase = true)) return false
    return true
}

internal fun resolveHeroSingleCoverUrl(pageCoverUri: String): String {
    val spotifyResolved = spotifyImageUrl(pageCoverUri).orEmpty()
    val ytmResolved = app.myspoti.api.resolveYtmCoverUri(spotifyResolved, null, minPx = CINEMA_COVER_MIN_PX)
    return app.myspoti.host.android.Covers.large(ytmResolved)
}

internal fun hubDownloadVisualState(
    busy: Boolean,
    downloadedCount: Int,
    totalDownloadable: Int,
    @Suppress("UNUSED_PARAMETER") listKeptOffline: Boolean,
    completeSnapshot: Boolean = true,
): HubDownloadVisualState = when {
    busy -> HubDownloadVisualState.BUSY
    completeSnapshot && totalDownloadable > 0 && downloadedCount >= totalDownloadable ->
        HubDownloadVisualState.DOWNLOADED
    else -> HubDownloadVisualState.IDLE
}

/**
 * Formats the single metadata line under the title (`@МаркГромов-ъ7к · 32 трека`),
 * keeping the track count once alongside the author without repeating a separate counter pill.
 */
internal fun buildHubMetaLine(
    page: ContextPageModel,
    trackCount: Int,
    downloadedCount: Int,
): String {
    val parts = ArrayList<String>(4)
    if (page.ownerName.isNotBlank()) {
        parts += page.ownerName
    }
    if (trackCount > 0) {
        val isLocalOnlyFallback = !page.complete &&
            page.metaLine.contains("только скачанные", ignoreCase = true)
        val isLocalRefreshing = !page.complete &&
            page.metaLine.contains("обновляем список", ignoreCase = true)
        val useCustomYtmLikedMeta = page.uri == "ytmusic:collection:liked" &&
            !page.complete &&
            page.metaLine.isNotBlank()
        when {
            isLocalRefreshing && downloadedCount > 0 -> {
                parts += "Скачано $downloadedCount"
                parts += "обновляем список"
            }
            isLocalOnlyFallback && downloadedCount > 0 -> {
                parts += "Скачано $downloadedCount"
                parts += "показаны только скачанные"
            }
            else -> {
                parts += if (useCustomYtmLikedMeta) page.metaLine else formatRuTrackCount(trackCount)
                if (downloadedCount > 0 && page.type != "downloads") {
                    parts += "скачано $downloadedCount"
                }
            }
        }
        if (page.type == "album" &&
            page.metaLine.isNotBlank() &&
            page.metaLine != page.ownerName &&
            !page.metaLine.contains("трек", ignoreCase = true)
        ) {
            parts += page.metaLine
        }
    } else {
        if (page.metaLine.isNotBlank() && page.metaLine != page.ownerName) {
            parts += page.metaLine
        }
        if (downloadedCount > 0 && page.type != "downloads") {
            parts += "скачано $downloadedCount"
        }
    }
    return parts.joinToString(" · ")
}

/**
 * Computes compact single-row action bar dimensions so Play (`42–44 dp`), tool circles (`24–32 dp`),
 * gaps (`3–5 dp`), and `Онлайн | Офлайн` never wrap or overflow on `360–390 dp` phones.
 */
internal fun computeHubActionBarSizing(
    availableWidthDp: Float,
    toolCount: Int,
): HubActionBarSizing {
    val count = toolCount.coerceAtLeast(1)
    val candidates = listOf(
        HubActionBarSizing(playSizeDp = 44, toolSizeDp = 32, gapDp = 5, pillHorizontalPadDp = 9),
        HubActionBarSizing(playSizeDp = 44, toolSizeDp = 32, gapDp = 4, pillHorizontalPadDp = 8),
        HubActionBarSizing(playSizeDp = 42, toolSizeDp = 30, gapDp = 4, pillHorizontalPadDp = 8),
        HubActionBarSizing(playSizeDp = 42, toolSizeDp = 28, gapDp = 4, pillHorizontalPadDp = 7),
        HubActionBarSizing(playSizeDp = 42, toolSizeDp = 26, gapDp = 3, pillHorizontalPadDp = 7),
        HubActionBarSizing(playSizeDp = 42, toolSizeDp = 24, gapDp = 3, pillHorizontalPadDp = 6),
    )
    for (c in candidates) {
        val estimatedPillWidth = 90f + c.pillHorizontalPadDp * 4f
        val toolsWidth = count * c.toolSizeDp + (count - 1).coerceAtLeast(0) * c.gapDp
        val total = c.playSizeDp + (c.gapDp + 2) + toolsWidth + 6f + estimatedPillWidth
        if (total <= availableWidthDp) return c
    }
    return candidates.last()
}

/** Ensures every compact circular action button achieves at least a `48 dp` touch target. */
internal fun computeHubTouchExpandDp(visualSizeDp: Int, minTargetDp: Int = 48): Float =
    ((minTargetDp - visualSizeDp).coerceAtLeast(0) / 2f)

internal fun cinemaBackdropAlpha(sdkInt: Int): Float =
    if (sdkInt >= 31) 0.68f else 0.45f

internal fun isLowResCoverUrl(url: String): Boolean {
    if (url.isBlank()) return true
    if (url.contains("ab67616d00004851")) return true
    if (url.contains("i.ytimg.com/") && url.endsWith("/default.jpg")) return true
    val wh = LOW_RES_WH_PATTERN.find(url)
    if (wh != null) {
        val w = wh.groupValues[1].toIntOrNull() ?: 0
        val h = wh.groupValues[2].toIntOrNull() ?: 0
        if (w < 300 || h < 300) return true
    }
    val s = LOW_RES_S_PATTERN.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
    if (s != null && s < 300) return true
    return false
}

internal fun selectCinemaBackdropCovers(
    pageCoverUri: String,
    tracks: List<SongsModel>,
    targetCount: Int = 3,
): List<String> {
    val count = targetCount.coerceIn(1, 6)
    val resolvedTracks = tracks
        .take(60)
        .mapNotNull { track ->
            val ytmResolved = app.myspoti.api.resolveYtmCoverUri(track.coverUri, track.url, minPx = CINEMA_COVER_MIN_PX)
            val enlarged = app.myspoti.host.android.Covers.large(ytmResolved)
            enlarged.takeIf { it.isNotBlank() }
        }
        .distinct()

    val highRes = resolvedTracks.filterNot(::isLowResCoverUrl)
    val selected = (highRes + resolvedTracks).distinct().take(count)
    if (selected.size >= count) return selected
    if (selected.isNotEmpty()) return List(count) { i -> selected[i % selected.size] }

    val resolvedPageCover = app.myspoti.host.android.Covers.large(
        app.myspoti.api.resolveYtmCoverUri(pageCoverUri, null, minPx = CINEMA_COVER_MIN_PX),
    )
    return if (resolvedPageCover.isNotBlank()) {
        List(count) { resolvedPageCover }
    } else {
        emptyList()
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun androidx.compose.foundation.layout.BoxScope.Mosaic5Backdrop(covers: List<String>) {
    // Variant A: 5 high-res asymmetric editorial mosaic tiles
    GlideImage(
        transition = CrossFade,
        model = covers[0],
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(186.dp)
            .offset(x = (-26).dp, y = (-18).dp)
            .graphicsLayer { rotationZ = -11f }
            .clip(RoundedCornerShape(22.dp)),
    )
    GlideImage(
        transition = CrossFade,
        model = covers[1 % covers.size],
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(174.dp)
            .align(Alignment.TopEnd)
            .offset(x = 24.dp, y = (-14).dp)
            .graphicsLayer { rotationZ = 10f }
            .clip(RoundedCornerShape(22.dp)),
    )
    GlideImage(
        transition = CrossFade,
        model = covers[2 % covers.size],
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(152.dp)
            .align(Alignment.BottomStart)
            .offset(x = 12.dp, y = 24.dp)
            .graphicsLayer { rotationZ = 6.5f }
            .clip(RoundedCornerShape(18.dp)),
    )
    GlideImage(
        transition = CrossFade,
        model = covers[3 % covers.size],
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(164.dp)
            .align(Alignment.BottomEnd)
            .offset(x = (-6).dp, y = 18.dp)
            .graphicsLayer { rotationZ = -7.5f }
            .clip(RoundedCornerShape(20.dp)),
    )
    GlideImage(
        transition = CrossFade,
        model = covers[4 % covers.size],
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(192.dp)
            .align(Alignment.TopCenter)
            .offset(y = 28.dp)
            .graphicsLayer { rotationZ = -2f }
            .clip(RoundedCornerShape(22.dp)),
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Gallery6Backdrop(covers: List<String>) {
    // Variant B: 6 high-res covers arranged in a full-bleed 3x2 gallery grid
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = 1.12f
                scaleY = 1.12f
                rotationZ = -3f
            }
            .padding(horizontal = 6.dp, vertical = 6.dp),
    ) {
        for (row in 0..1) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                for (col in 0..2) {
                    val idx = (row * 3 + col) % covers.size
                    GlideImage(
                        transition = CrossFade,
                        model = covers[idx],
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(RoundedCornerShape(14.dp)),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun androidx.compose.foundation.layout.BoxScope.Classic3Backdrop(covers: List<String>) {
    // Variant C: classic 3 tilted cinema tiles
    GlideImage(
        transition = CrossFade,
        model = covers[0],
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(210.dp)
            .offset(x = (-32).dp, y = (-18).dp)
            .graphicsLayer { rotationZ = -13f }
            .clip(RoundedCornerShape(24.dp)),
    )
    GlideImage(
        transition = CrossFade,
        model = covers[1 % covers.size],
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(224.dp)
            .align(Alignment.TopEnd)
            .offset(x = 34.dp, y = (-26).dp)
            .graphicsLayer { rotationZ = 12f }
            .clip(RoundedCornerShape(26.dp)),
    )
    GlideImage(
        transition = CrossFade,
        model = covers[2 % covers.size],
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(204.dp)
            .align(Alignment.TopCenter)
            .offset(y = 20.dp)
            .graphicsLayer { rotationZ = -2.5f }
            .clip(RoundedCornerShape(24.dp)),
    )
}

internal fun formatRuTrackCount(count: Int): String {
    val safe = count.coerceAtLeast(0)
    val mod100 = safe % 100
    val mod10 = safe % 10
    val noun = when {
        mod100 in 11..14 -> "треков"
        mod10 == 1 -> "трек"
        mod10 in 2..4 -> "трека"
        else -> "треков"
    }
    return "${formatCountWithSpaces(safe)} $noun"
}

private fun formatCountWithSpaces(n: Int): String =
    n.coerceAtLeast(0).toString().reversed().chunked(3).joinToString(" ").reversed()
