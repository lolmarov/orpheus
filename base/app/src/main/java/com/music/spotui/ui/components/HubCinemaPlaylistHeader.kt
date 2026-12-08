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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.CollageStyle
import com.music.spotui.data.preferences.CollageStylePref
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
    state: ContextHeaderState,
    actions: ContextHeaderActions,
) {
    val page = state.page
    val isYtm = state.isYtm
    val service = if (isYtm) ServiceSource.YTM else ServiceSource.SPOTIFY
    val isLiked = state.isLiked
    val kindLabel = when {
        isLiked -> "ИЗБРАННОЕ"
        page.type == "album" -> "АЛЬБОМ"
        else -> "ПЛЕЙЛИСТ"
    }
    val svcLabel = if (isYtm) "YT MUSIC" else "SPOTIFY"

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
        // 1. Edge-to-edge lightly blurred cinema backdrop with deep dark scrim so text stays sharp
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

            // Softened vertical cinema scrim fading seamlessly into #080A0F + full-bleed radial coral wash (zero seam)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x52080A0F),
                            0.46f to Color(0xBF080A0F),
                            0.84f to Color(0xF2080A0F),
                            1.0f to OrpheusColors.Background,
                        ),
                    )
                    .drawBehind {
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(OrpheusColors.AccentCoral.copy(alpha = 0.16f), Color.Transparent),
                                center = Offset(size.width * 0.5f, size.height * 0.78f),
                                radius = size.maxDimension * 0.62f,
                            ),
                        )
                    },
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
                        .wideClickable { actions.onBack() },
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.accessibility_navigate_back),
                        tint = OrpheusColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }

                PlaylistModePill(
                    preferOffline = state.preferOffline,
                    onlineAvailable = state.onlineAvailable,
                    useSoftMatte = true,
                    onSelect = actions.onToggleOffline,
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

                if (state.trackCount > 0) {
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
                            text = if (isLiked) formatCountWithSpaces(state.trackCount) else formatRuTrackCount(state.trackCount),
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
                if (state.downloadedCount > 0) add("${state.downloadedCount} офлайн")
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
                        .pressable(0.94f) { actions.onPlayPause() }
                        .padding(horizontal = 16.dp),
                ) {
                    PlayPauseIcon(
                        playing = state.playingThisContext,
                        contentDescription = if (state.playingThisContext) {
                            stringResource(R.string.content_description_pause_button)
                        } else {
                            stringResource(R.string.content_description_play_button)
                        },
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = if (state.playingThisContext) "Пауза" else "Слушать",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }

                Spacer(Modifier.width(6.dp))

                // Tool buttons inside dock with 1dp hairline dividers
                DownloadToggleButton(
                    busy = state.downloadBusy,
                    downloaded = state.downloadedCount,
                    total = state.totalDownloadable,
                    modifier = Modifier.padding(horizontal = 8.dp),
                    onClick = actions.onDownloadClick,
                )

                if (state.showDeleteDownloads) {
                    DockDivider()
                    DeleteDownloadsButton(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        onClick = actions.onDeleteDownloadsClick,
                    )
                }

                if (state.canAddSongs) {
                    DockDivider()
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .pressable(0.9f) { actions.onAddSongsClick() },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.add_songs_title),
                            tint = OrpheusColors.TextPrimary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }

                if (state.showSaveHeart) {
                    DockDivider()
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .clickable { actions.onSaveClick() },
                    ) {
                        HeartGlyph(
                            color = if (state.isSaved) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (state.canSearch) {
                    DockDivider()
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .pressable(0.9f) { actions.onSearchClick() },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = stringResource(R.string.find_in_context_edit_text_playlist_hint),
                            tint = if (state.searchActive) OrpheusColors.AccentCoral else OrpheusColors.TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (state.showMoreMenu) {
                    DockDivider()
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .pressable(0.9f) { actions.onMoreClick() },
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

internal const val CINEMA_BACKDROP_BLUR_DP = 4
internal const val CINEMA_COVER_MIN_PX = 600
private val LOW_RES_WH_PATTERN = Regex("""=w(\d+)-h(\d+)""")
private val LOW_RES_S_PATTERN = Regex("""=s(\d+)""")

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
