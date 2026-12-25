package com.music.spotui.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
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
import com.music.spotui.ui.screens.HubHomeScreen
import com.music.spotui.ui.screens.YtmHomeScreen
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusLyreMark
import com.music.spotui.ui.theme.SpotifyBadge
import com.music.spotui.ui.theme.YouTubeMusicBadge

/**
 * Optically centered Orpheus center button (`50×50 dp`, `28 dp` lyre inside) embedded
 * directly inside the 5-slot bottom bar. Floats cleanly in Hub mode when closed; shows
 * a subtle tinted circle, border, and glow when [switcherOpen] is true or in non-Hub modes.
 * Tap or long-press toggles the floating 3-mode capsule above the dock.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CenterModeOrb(
    mode: AppMode,
    switcherOpen: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    lyreSize: androidx.compose.ui.unit.Dp = 28.dp,
    lyreStrokeWidth: Float = 34f,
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
            switcherOpen && mode == AppMode.HUB -> Color(0xFF1F2538)
            switcherOpen && mode == AppMode.SPOTIFY -> Color(0xFF192D21)
            switcherOpen && mode == AppMode.YTM -> Color(0xFF2E171C)
            mode == AppMode.SPOTIFY -> Color(0xFF132219)
            mode == AppMode.YTM -> Color(0xFF241216)
            else -> Color.Transparent
        },
        animationSpec = tween(200),
        label = "orbBg",
    )
    val modeAccent by animateColorAsState(
        targetValue = when (mode) {
            AppMode.HUB -> OrpheusColors.AccentCoral
            AppMode.SPOTIFY -> OrpheusColors.SpotifyBrand
            AppMode.YTM -> OrpheusColors.YtmAccent
        },
        animationSpec = tween(220),
        label = "orbAccent",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            switcherOpen -> modeAccent.copy(alpha = 0.65f)
            mode != AppMode.HUB -> modeAccent.copy(alpha = 0.42f)
            else -> Color.Transparent
        },
        animationSpec = tween(200),
        label = "orbBorder",
    )
    val glowAlpha by animateFloatAsState(
        targetValue = when {
            switcherOpen -> 0.14f
            mode != AppMode.HUB -> 0.08f
            else -> 0.0f
        },
        animationSpec = tween(200),
        label = "orbGlowAlpha",
    )
    val description = stringResource(R.string.nav_mode_switcher)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(50.dp)
            .clipToBounds()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .drawBehind {
                if (glowAlpha > 0.001f) {
                    val glowRadius = size.minDimension * 0.58f
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to modeAccent.copy(alpha = glowAlpha),
                            0.72f to modeAccent.copy(alpha = glowAlpha * 0.48f),
                            1.0f to Color.Transparent,
                            radius = glowRadius,
                        ),
                        radius = glowRadius,
                    )
                }
            }
            .clip(CircleShape)
            .background(bgColor)
            .border(
                width = 1.dp,
                color = borderColor,
                shape = CircleShape,
            )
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
            modifier = Modifier.size(lyreSize),
            strokeWidth = lyreStrokeWidth,
        )
    }
}

/**
 * Floating 3-mode switcher capsule (`Хаб`, `YT Music`, `Spotify`) that springs up above the
 * bottom dock when the user taps or holds the center Orpheus orb.
 * Only the active mode expands with its label (strictly centered); the other two collapse to compact icon pills.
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
    val pills = remember(currentMode) { modeSwitcherPillStates(currentMode) }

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
                    .shadow(16.dp, RoundedCornerShape(25.dp))
                    .height(50.dp)
                    .clip(RoundedCornerShape(25.dp))
                    .background(OrpheusColors.SurfaceElevated)
                    .border(1.2.dp, Color(0xFF2C354D), RoundedCornerShape(25.dp))
                    .padding(5.dp),
            ) {
                pills.forEach { pill ->
                    val active = pill.expanded
                    val pillWidth by animateDpAsState(
                        targetValue = if (active) 116.dp else 42.dp,
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
                        label = "pillWidth_${pill.mode.name}",
                    )
                    val pillBg by animateColorAsState(
                        targetValue = when {
                            !active -> Color(0xFF1D2232)
                            pill.mode == AppMode.HUB -> Color(0xFF262D42)
                            pill.mode == AppMode.YTM -> Color(0xFF2A1418)
                            else -> Color(0xFF12241A)
                        },
                        animationSpec = tween(180),
                        label = "pillBg_${pill.mode.name}",
                    )
                    val activeBorder = when (pill.mode) {
                        AppMode.HUB -> OrpheusColors.AccentCoral.copy(alpha = 0.40f)
                        AppMode.YTM -> OrpheusColors.YtmAccent.copy(alpha = 0.53f)
                        AppMode.SPOTIFY -> OrpheusColors.SpotifyBrand.copy(alpha = 0.53f)
                    }
                    val accessibleLabel = when (pill.mode) {
                        AppMode.HUB -> stringResource(R.string.mode_hub)
                        AppMode.YTM -> stringResource(R.string.mode_ytm)
                        AppMode.SPOTIFY -> stringResource(R.string.mode_spotify)
                    }
                    val pillLabel = when (pill.mode) {
                        AppMode.HUB -> stringResource(R.string.mode_hub)
                        AppMode.YTM -> stringResource(R.string.mode_ytm_short)
                        AppMode.SPOTIFY -> stringResource(R.string.mode_spotify)
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .width(pillWidth)
                            .height(40.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(pillBg)
                            .then(
                                if (active) Modifier.border(1.dp, activeBorder, RoundedCornerShape(20.dp))
                                else Modifier
                            )
                            .semantics { contentDescription = accessibleLabel }
                            .clickable { onSelectMode(pill.mode) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = if (active) 10.dp else 0.dp),
                        ) {
                            when (pill.mode) {
                                AppMode.HUB -> OrpheusLyreMark(
                                    modifier = Modifier.size(24.dp).graphicsLayer { scaleX = 1.5f; scaleY = 1.5f },
                                    strokeWidth = 20f,
                                )
                                AppMode.YTM -> YouTubeMusicBadge(modifier = Modifier.size(22.dp))
                                AppMode.SPOTIFY -> SpotifyBadge(modifier = Modifier.size(22.dp))
                            }
                            AnimatedVisibility(
                                visible = pill.showLabel,
                                enter = fadeIn(tween(140)) + expandHorizontally(expandFrom = Alignment.Start),
                                exit = fadeOut(tween(100)) + shrinkHorizontally(shrinkTowards = Alignment.Start),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = pillLabel,
                                        color = if (pill.mode == AppMode.HUB) OrpheusColors.TextPrimary else Color.White,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 3-mode Home dispatcher:
 * - HUB -> [HubHomeScreen] (Orpheus Bento, 2x2 Main Recs, Spotify & YTM shelves, Recently Played)
 * - YTM -> [YtmHomeScreen] (Native #030303 YouTube Music Home)
 * - SPOTIFY -> [HomeScreen] (Original Spotify Home)
 */
@Composable
internal fun ModeHomeScreen(navController: NavController) {
    when (AppModePref.mode) {
        AppMode.HUB -> HubHomeScreen(navController)
        AppMode.YTM -> YtmHomeScreen(navController)
        AppMode.SPOTIFY -> HomeScreen(navController)
    }
}
