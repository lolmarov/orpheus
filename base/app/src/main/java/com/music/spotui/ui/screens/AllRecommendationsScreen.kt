package com.music.spotui.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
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
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.ServiceCornerBadge
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.theme.OrpheusColors

/**
 * Full-list grid screen opened from Hub Home / Explore "Все ›" links
 * (`spotify`, `ytm`, `releases`, or `videos`).
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun AllRecommendationsScreen(
    navController: NavController,
    service: String,
) {
    val homeState by DualHomeRepository.homeState.collectAsState()
    val exploreState by DualHomeRepository.exploreState.collectAsState()

    LaunchedEffect(service) {
        when (service) {
            "releases", "videos" -> DualHomeRepository.loadExplore()
            else -> DualHomeRepository.loadHome()
        }
    }

    val title = when (service) {
        "spotify" -> "Все рекомендации Spotify"
        "ytm" -> "Все рекомендации YT Music"
        "releases" -> "Новые релизы"
        "videos" -> "Клипы и лайвы"
        else -> "Все рекомендации"
    }
    val inlineService = when (service) {
        "spotify" -> ServiceSource.SPOTIFY
        "ytm", "videos" -> ServiceSource.YTM
        else -> null
    }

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
                ServiceInlineIcon(inlineService, size = 18.dp)
            }
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (service == "videos") {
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
            val cards = when (service) {
                "spotify" -> (homeState.mainRecommendations.filter { it.service == ServiceSource.SPOTIFY } + homeState.spotifyShelf)
                    .distinctBy { it.uri.ifBlank { it.id } }
                "ytm" -> (homeState.mainRecommendations.filter { it.service == ServiceSource.YTM } + homeState.ytmShelf)
                    .distinctBy { it.uri.ifBlank { it.id } }
                "releases" -> exploreState.newReleases
                else -> emptyList()
            }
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
