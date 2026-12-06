package com.music.spotui.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.theme.OrpheusColors

/**
 * Option A ("Full-Bleed Cinema") header rendered ONLY when viewing playlists, albums,
 * or «Любимые треки» inside Orpheus Hub mode (`AppMode.HUB`).
 *
 * Replaces the Spotify-cloned centered square cover with a lightly blurred, deeply scrimmed
 * edge-to-edge collage of track covers plus a unified frosted control dock (`Слушать`,
 * `↓`, `🗑`, `🔍`) with Shuffle / Sort / Liked `⋮` removed.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HubCinemaPlaylistHeader(
    page: ContextPageModel,
    trackCount: Int,
    downloadedCount: Int,
    totalDownloadable: Int,
    downloadBusy: Boolean,
    listKeptOffline: Boolean,
    preferOffline: Boolean,
    onlineAvailable: Boolean,
    playingThisContext: Boolean,
    searchActive: Boolean,
    canAddSongs: Boolean,
    canSearch: Boolean,
    showSaveHeart: Boolean,
    isSaved: Boolean,
    showMoreMenu: Boolean,
    onBack: () -> Unit,
    onToggleOffline: (Boolean) -> Unit,
    onPlayPause: () -> Unit,
    onDownloadClick: () -> Unit,
    onDeleteDownloadsClick: () -> Unit,
    onSearchClick: () -> Unit,
    onAddSongsClick: () -> Unit,
    onSaveClick: () -> Unit,
    onMoreClick: () -> Unit,
) {
    val isYtm = page.uri.startsWith("ytmusic:")
    val service = if (isYtm) ServiceSource.YTM else ServiceSource.SPOTIFY
    val isLiked = page.type == "liked" || page.type == "liked-artist" || page.type == "liked-ytm"
    val kindLabel = when {
        isLiked -> "ИЗБРАННОЕ"
        page.type == "album" -> "АЛЬБОМ"
        else -> "ПЛЕЙЛИСТ"
    }
    val svcLabel = if (isYtm) "YT MUSIC" else "SPOTIFY"

    val backdropCovers = remember(page.uri, page.coverUri, page.tracks.size) {
        val fromTracks = page.tracks
            .take(30)
            .mapNotNull { it.coverUri.takeIf { u -> u.isNotBlank() } }
            .distinct()
            .take(3)
        when {
            fromTracks.size >= 3 -> fromTracks
            fromTracks.isNotEmpty() -> List(3) { i -> fromTracks[i % fromTracks.size] }
            page.coverUri.isNotBlank() -> listOf(page.coverUri, page.coverUri, page.coverUri)
            else -> emptyList()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(OrpheusColors.Background),
    ) {
        // 1. Edge-to-edge lightly blurred cinema backdrop with deep dark scrim so text stays sharp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(344.dp)
                .clip(RoundedCornerShape(0.dp)),
        ) {
            if (backdropCovers.isNotEmpty()) {
                val blurMod = if (Build.VERSION.SDK_INT >= 31) Modifier.blur(9.dp) else Modifier
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(cinemaBackdropAlpha(Build.VERSION.SDK_INT))
                        .then(blurMod),
                ) {
                    // Left tilted tile
                    GlideImage(
                        transition = CrossFade,
                        model = backdropCovers[0],
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(210.dp)
                            .offset(x = (-32).dp, y = (-18).dp)
                            .graphicsLayer { rotationZ = -13f }
                            .clip(RoundedCornerShape(24.dp)),
                    )
                    // Right tilted tile
                    GlideImage(
                        transition = CrossFade,
                        model = backdropCovers[1 % backdropCovers.size],
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(224.dp)
                            .align(Alignment.TopEnd)
                            .offset(x = 34.dp, y = (-26).dp)
                            .graphicsLayer { rotationZ = 12f }
                            .clip(RoundedCornerShape(26.dp)),
                    )
                    // Center tile
                    GlideImage(
                        transition = CrossFade,
                        model = backdropCovers[2 % backdropCovers.size],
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
            }

            // Strong vertical cinema scrim fading seamlessly into #080A0F
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x70080A0F),
                            0.46f to Color(0xCC080A0F),
                            0.84f to Color(0xF5080A0F),
                            1.0f to OrpheusColors.Background,
                        ),
                    ),
            )
            // Soft radial coral tint
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(OrpheusColors.AccentCoral.copy(alpha = 0.16f), Color.Transparent),
                            radius = 520f,
                        ),
                    ),
            )
        }

        // 2. Foreground Chrome: Status-safe Top Bar + Editorial Title + Frosted Action Dock
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 18.dp),
        ) {
            // Top bar: Back circle + Онлайн|Офлайн pill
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
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color(0xA80B0E17))
                        .border(1.dp, Color(0x28FFFFFF), CircleShape)
                        .wideClickable { onBack() },
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.accessibility_navigate_back),
                        tint = OrpheusColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }

                PlaylistModePill(
                    preferOffline = preferOffline,
                    onlineAvailable = onlineAvailable,
                    useSoftMatte = true,
                    onSelect = onToggleOffline,
                )
            }

            Spacer(Modifier.height(62.dp))

            // Source eyebrow & Heart/Count badge
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xA80B0E17))
                        .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(12.dp))
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    ServiceInlineIcon(service = service, size = 15.dp)
                    Text(
                        text = "$svcLabel · $kindLabel",
                        color = Color(0xFFD8DEEC),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                    )
                }

                if (trackCount > 0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(OrpheusColors.AccentCoral.copy(alpha = 0.14f))
                            .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.44f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        if (isLiked) {
                            HeartGlyph(color = OrpheusColors.AccentCoral, modifier = Modifier.size(12.dp))
                        }
                        Text(
                            text = if (isLiked) formatCountWithSpaces(trackCount) else formatRuTrackCount(trackCount),
                            color = OrpheusColors.TextPrimary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = page.name,
                color = OrpheusColors.TextPrimary,
                fontSize = 30.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val metaParts = buildList {
                if (page.ownerName.isNotBlank()) add(page.ownerName)
                if (downloadedCount > 0) add("$downloadedCount офлайн")
                else if (page.metaLine.isNotBlank() && page.metaLine != page.ownerName) add(page.metaLine)
            }
            if (metaParts.isNotEmpty()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    text = metaParts.joinToString(" · "),
                    color = Color(0xFFB0B8CC),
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
                    color = OrpheusColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(16.dp))

            // 3. Unified Floating Frosted Control Dock (NO Shuffle, NO Sort, NO ⋮ on Liked Songs!)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .shadow(12.dp, RoundedCornerShape(20.dp))
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xEB111622))
                    .border(1.dp, Color(0x20FFFFFF), RoundedCornerShape(20.dp))
                    .padding(horizontal = 7.dp),
            ) {
                // Play CTA pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .height(40.dp)
                        .weight(1f)
                        .clip(RoundedCornerShape(15.dp))
                        .background(OrpheusColors.AccentCoral)
                        .pressable(0.94f) { onPlayPause() }
                        .padding(horizontal = 16.dp),
                ) {
                    PlayPauseIcon(
                        playing = playingThisContext,
                        contentDescription = if (playingThisContext) {
                            stringResource(R.string.content_description_pause_button)
                        } else {
                            stringResource(R.string.content_description_play_button)
                        },
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = if (playingThisContext) "Пауза" else "Слушать",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }

                Spacer(Modifier.width(6.dp))

                // Tool buttons inside dock with 1dp hairline dividers
                DownloadToggleButton(
                    busy = downloadBusy,
                    downloaded = downloadedCount,
                    total = totalDownloadable,
                    modifier = Modifier.padding(horizontal = 8.dp),
                    onClick = onDownloadClick,
                )

                if (downloadedCount > 0 || listKeptOffline) {
                    DockDivider()
                    DeleteDownloadsButton(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        onClick = onDeleteDownloadsClick,
                    )
                }

                if (canAddSongs) {
                    DockDivider()
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .pressable(0.9f) { onAddSongsClick() },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.add_songs_title),
                            tint = OrpheusColors.TextPrimary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }

                if (showSaveHeart) {
                    DockDivider()
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .clickable { onSaveClick() },
                    ) {
                        HeartGlyph(
                            color = if (isSaved) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (canSearch) {
                    DockDivider()
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .pressable(0.9f) { onSearchClick() },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = stringResource(R.string.find_in_context_edit_text_playlist_hint),
                            tint = if (searchActive) OrpheusColors.AccentCoral else OrpheusColors.TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (showMoreMenu) {
                    DockDivider()
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .pressable(0.9f) { onMoreClick() },
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.content_description_context_menu),
                            tint = OrpheusColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun DockDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(22.dp)
            .background(Color(0x18FFFFFF)),
    )
}

internal fun cinemaBackdropAlpha(sdkInt: Int): Float =
    if (sdkInt >= 31) 0.54f else 0.36f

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
