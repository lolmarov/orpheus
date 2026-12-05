package com.music.spotui.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.ui.screens.HomeScreen
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusLyreMark
import com.music.spotui.ui.theme.SpotifyBadge
import com.music.spotui.ui.theme.YouTubeMusicBadge

/**
 * Flush circular Orpheus center button (`44×44 dp`) embedded directly inside the 5-slot bottom bar.
 * Tap or long-press toggles the floating 3-mode capsule above the dock.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CenterModeOrb(
    mode: AppMode,
    switcherOpen: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "orbScale",
    )
    val bgColor by animateColorAsState(
        targetValue = when {
            switcherOpen -> Color(0xFF1D2234)
            mode == AppMode.SPOTIFY -> Color(0xFF18231C)
            mode == AppMode.YTM -> Color(0xFF231418)
            else -> OrpheusColors.OrbBackground
        },
        animationSpec = tween(200),
        label = "orbBg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            switcherOpen -> OrpheusColors.AccentCoral
            mode == AppMode.SPOTIFY -> OrpheusColors.SpotifyBrand
            mode == AppMode.YTM -> OrpheusColors.YtmAccent
            else -> OrpheusColors.OrbBorder
        },
        animationSpec = tween(200),
        label = "orbBorder",
    )
    val description = stringResource(R.string.nav_mode_switcher)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(bgColor)
            .border(1.5.dp, borderColor, CircleShape)
            .semantics { contentDescription = description }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClickLabel = description,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggle()
                },
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onToggle()
                },
            ),
    ) {
        OrpheusLyreMark(
            modifier = Modifier.size(22.dp),
            strokeWidth = 30f,
        )
    }
}

/**
 * Floating 3-mode switcher capsule (`Хаб`, `YouTube Music`, `Spotify`) that springs up above the
 * bottom dock when the user taps or holds the center Orpheus orb.
 */
@Composable
internal fun ModeSwitcherOverlay(
    open: Boolean,
    currentMode: AppMode,
    hasMiniPlayer: Boolean,
    isLargeRail: Boolean,
    onSelectMode: (AppMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val bottomPadding = when {
        isLargeRail -> 24.dp
        hasMiniPlayer -> 142.dp
        else -> 78.dp
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = open,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(180)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF05070C).copy(alpha = 0.58f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }

        AnimatedVisibility(
            visible = open,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = bottomPadding),
            enter = fadeIn(tween(180)) +
                slideInVertically(
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                    initialOffsetY = { it / 2 },
                ) +
                scaleIn(
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                    initialScale = 0.86f,
                ),
            exit = fadeOut(tween(150)) +
                slideOutVertically(tween(150)) { it / 3 } +
                scaleOut(tween(150), targetScale = 0.90f),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .shadow(16.dp, RoundedCornerShape(24.dp))
                    .height(48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(OrpheusColors.SurfaceRaised)
                    .border(1.dp, OrpheusColors.SwitcherBorder, RoundedCornerShape(24.dp))
                    .padding(5.dp),
            ) {
                // Hub pill (lyre + label)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(19.dp))
                        .background(
                            if (currentMode == AppMode.HUB) OrpheusColors.SwitcherActive
                            else OrpheusColors.SwitcherInactive
                        )
                        .clickable { onSelectMode(AppMode.HUB) }
                        .padding(horizontal = 14.dp),
                ) {
                    OrpheusLyreMark(modifier = Modifier.size(16.dp), strokeWidth = 34f)
                    Text(
                        text = stringResource(R.string.mode_hub),
                        color = OrpheusColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                // YouTube Music pill
                val ytmLabel = stringResource(R.string.mode_ytm)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(54.dp)
                        .height(38.dp)
                        .clip(RoundedCornerShape(19.dp))
                        .background(
                            if (currentMode == AppMode.YTM) OrpheusColors.SwitcherActive
                            else OrpheusColors.SwitcherInactive
                        )
                        .semantics { contentDescription = ytmLabel }
                        .clickable { onSelectMode(AppMode.YTM) },
                ) {
                    YouTubeMusicBadge(modifier = Modifier.size(22.dp))
                }

                // Spotify pill
                val spotifyLabel = stringResource(R.string.mode_spotify)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(54.dp)
                        .height(38.dp)
                        .clip(RoundedCornerShape(19.dp))
                        .background(
                            if (currentMode == AppMode.SPOTIFY) OrpheusColors.SwitcherActive
                            else OrpheusColors.SwitcherInactive
                        )
                        .semantics { contentDescription = spotifyLabel }
                        .clickable { onSelectMode(AppMode.SPOTIFY) },
                ) {
                    SpotifyBadge(modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

/**
 * 3-mode Home dispatcher.
 * Hub & Spotify reuse the existing HomeScreen for now (Hub Bento Home arrives in Ticket 04),
 * while YTM renders a clean native-palette transition bridge until Ticket 03.
 */
@Composable
internal fun ModeHomeScreen(navController: NavController) {
    when (AppModePref.mode) {
        AppMode.HUB, AppMode.SPOTIFY -> HomeScreen(navController)
        AppMode.YTM -> YtmModeBridgeHome(navController)
    }
}

@Composable
private fun YtmModeBridgeHome(navController: NavController) {
    Column(modifier = Modifier.fillMaxSize().background(AppBackground)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            YouTubeMusicBadge(modifier = Modifier.size(22.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.mode_ytm),
                    color = AppText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.mode_ytm_stub_subtitle),
                    color = AppMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            HomeScreen(navController)
        }
    }
}

/**
 * Placeholder Explore tab ("Обзор") for Ticket 01 before Ticket 03/04 implement full Hub & YTM Explore.
 */
@Composable
internal fun ExploreStubScreen(navController: NavController) {
    val mode = AppModePref.mode
    Surface(modifier = Modifier.fillMaxSize(), color = AppBackground) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (mode) {
                    AppMode.HUB -> OrpheusLyreMark(modifier = Modifier.size(24.dp), strokeWidth = 30f)
                    AppMode.YTM -> YouTubeMusicBadge(modifier = Modifier.size(24.dp))
                    AppMode.SPOTIFY -> SpotifyBadge(modifier = Modifier.size(24.dp))
                }
                Text(
                    text = stringResource(R.string.nav_explore),
                    color = AppText,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        when (mode) {
                            AppMode.HUB -> OrpheusColors.Surface
                            AppMode.YTM -> OrpheusColors.YtmSurface
                            AppMode.SPOTIFY -> Color(0xFF1F1F1F)
                        }
                    )
                    .border(
                        width = 1.dp,
                        color = if (mode == AppMode.HUB) OrpheusColors.HairlineBorder else Color.White.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(16.dp),
                    )
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = when (mode) {
                        AppMode.HUB -> stringResource(R.string.mode_hub_title)
                        AppMode.YTM -> stringResource(R.string.mode_ytm)
                        AppMode.SPOTIFY -> stringResource(R.string.mode_spotify)
                    },
                    color = AppText,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.explore_stub_subtitle),
                    color = AppMuted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                Button(
                    onClick = { navController.navigate(Routes.NewReleases.route) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppAccent,
                        contentColor = if (mode == AppMode.SPOTIFY) Color.Black else Color.White,
                    ),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.explore_open_releases),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
