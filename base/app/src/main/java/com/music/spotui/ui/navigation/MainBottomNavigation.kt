package com.music.spotui.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.ui.components.MiniPlayer
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppShade
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.OrpheusColors

/**
 * Re-tapping the tab you are already on scrolls Home/Library back to the top or focuses Search.
 */
object TabReselect {
    private val _home = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
        extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    private val _library = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
        extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    private val _search = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
        extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )

    val home: kotlinx.coroutines.flow.SharedFlow<Unit> = _home
    val library: kotlinx.coroutines.flow.SharedFlow<Unit> = _library
    val search: kotlinx.coroutines.flow.SharedFlow<Unit> = _search

    fun emit(route: String) {
        when (route) {
            Routes.Home.route -> _home.tryEmit(Unit)
            Routes.Library.route -> _library.tryEmit(Unit)
            Routes.Search.route -> _search.tryEmit(Unit)
        }
    }
}

@Composable
fun MainBottomNavigation(
    navController: NavHostController,
    switcherOpen: Boolean = false,
    onToggleSwitcher: () -> Unit = {},
    onCreatePlaylist: () -> Unit = {},
) {
    val shownRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    val fullScreen = shownRoute == Routes.Player.route || shownRoute == Routes.Queue.route
    val hasTrack = com.music.spotui.di.Graph.currentSongState.title.value.isNotBlank()
    val mode = AppModePref.mode

    AnimatedVisibility(
        visible = !fullScreen,
        enter = androidx.compose.animation.EnterTransition.None,
        exit = androidx.compose.animation.ExitTransition.None,
        content = {
            Box(
                contentAlignment = Alignment.BottomCenter,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (com.music.spotui.data.preferences.SolidNavBar.on) Modifier.background(AppShade)
                        else Modifier.background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.3f to AppShade.copy(alpha = 0.7f),
                                0.6f to AppShade.copy(alpha = 0.92f),
                                1f to AppShade,
                            )
                        )
                    )
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {
                    AnimatedVisibility(
                        visible = hasTrack,
                        enter = slideInVertically(initialOffsetY = { it }),
                        exit = slideOutVertically(targetOffsetY = { it }),
                        content = {
                            Box(Modifier.fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                                Box(
                                    if (com.music.spotui.ui.components.windowSize().large)
                                        Modifier.widthIn(max = com.music.spotui.ui.components.WindowSize.MaxMiniPlayerWidth)
                                    else Modifier
                                ) {
                                    MiniPlayer()
                                }
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(4.dp))
                    val tabs = rememberTabNavigation(navController)
                    if (!com.music.spotui.ui.components.windowSize().large) {
                        val navBg = when (mode) {
                            AppMode.HUB -> OrpheusColors.Background
                            AppMode.YTM -> Color(0xFF0F0F0F)
                            AppMode.SPOTIFY -> Color(0xFF0F0F0F)
                        }
                        val dividerColor = when (mode) {
                            AppMode.HUB -> OrpheusColors.Divider
                            AppMode.YTM, AppMode.SPOTIFY -> Color(0xFF222222)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(navBg)
                        ) {
                            HorizontalDivider(thickness = 1.dp, color = dividerColor)
                            // 5 equal slots per active mode with [Orpheus] strictly centered at index 2.
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(NavBarHeight),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val slots = navSlotsForMode(mode)
                                slots.forEach { slot ->
                                    if (slot == NavSlotKind.ORB) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                                .clipToBounds(),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            CenterModeOrb(
                                                mode = mode,
                                                switcherOpen = switcherOpen,
                                                onToggle = onToggleSwitcher,
                                                lyreSize = 46.dp,
                                                lyreStrokeWidth = 20f,
                                            )
                                        }
                                    } else {
                                        val tabSpec = slot.toTabSpec(mode)
                                        NavBarTab(
                                            iconRes = tabSpec.iconRes,
                                            label = stringResource(tabSpec.labelRes),
                                            selected = tabSpec.route != null && tabs.selected == tabSpec.route,
                                            selectedVector = tabSpec.selectedVector,
                                            unselectedVector = tabSpec.unselectedVector,
                                            onClick = {
                                                if (slot == NavSlotKind.CREATE) onCreatePlaylist()
                                                else tabSpec.destination?.let { tabs.open(it) }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    )
}

private data class NavTabSpec(
    val iconRes: Int,
    @androidx.annotation.StringRes val labelRes: Int,
    val destination: Routes?,
    val selectedVector: ImageVector? = null,
    val unselectedVector: ImageVector? = null,
) {
    val route: String? get() = destination?.route
}

private fun NavSlotKind.toTabSpec(mode: AppMode): NavTabSpec = when (this) {
    NavSlotKind.HOME -> NavTabSpec(Routes.Home.icon, Routes.Home.labelRes, Routes.Home)
    NavSlotKind.EXPLORE -> NavTabSpec(
        iconRes = Routes.Explore.icon,
        labelRes = Routes.Explore.labelRes,
        destination = Routes.Explore,
        selectedVector = Icons.Filled.Explore,
        unselectedVector = Icons.Outlined.Explore,
    )
    NavSlotKind.SEARCH -> NavTabSpec(Routes.Search.icon, Routes.Search.labelRes, Routes.Search)
    NavSlotKind.SAMPLES -> NavTabSpec(Routes.Samples.icon, Routes.Samples.labelRes, Routes.Samples)
    NavSlotKind.LIBRARY -> NavTabSpec(
        iconRes = Routes.Library.icon,
        labelRes = if (mode == AppMode.YTM) app.myspoti.engine.R.string.nav_ytm_library
        else app.myspoti.engine.R.string.nav_library_hub,
        destination = Routes.Library,
    )
    NavSlotKind.CREATE -> NavTabSpec(
        iconRes = app.myspoti.engine.R.drawable.ic_nav_create,
        labelRes = app.myspoti.engine.R.string.nav_create,
        destination = null,
    )
    NavSlotKind.ORB -> NavTabSpec(0, 0, null)
}

private class TabNavigation(
    private val navController: NavHostController,
    val selected: String,
    private val currentRoute: String?,
) {
    fun open(item: Routes) {
        if (item.route == selected) {
            if (currentRoute == item.route) {
                TabReselect.emit(item.route)
            } else if (!navController.popBackStack(item.route, inclusive = false)) {
                navController.navigateTopLevelTab(item.route, saveState = false, restoreState = false)
            }
        } else {
            navController.navigateTopLevelTab(item.route)
        }
    }
}

@Composable
private fun rememberTabNavigation(navController: NavHostController): TabNavigation {
    val navStack by navController.currentBackStackEntryAsState()
    val currentRoute = navStack?.destination?.route
    val mode = AppModePref.mode
    val modeRoutes = remember(mode) { tabRoutesForMode(mode) }
    val backStack by navController.currentBackStack.collectAsState()
    val backStackRoutes = remember(backStack) {
        backStack.mapNotNull { it.destination.route }
    }
    val selected = resolveSelectedTabRoute(currentRoute, modeRoutes, backStackRoutes)
    return TabNavigation(navController, selected, currentRoute)
}

/**
 * Large windows (tablets, foldables, DeX): the tabs and mode orb in a rail down the left side.
 */
@Composable
fun MainNavigationRail(
    navController: NavHostController,
    switcherOpen: Boolean = false,
    onToggleSwitcher: () -> Unit = {},
    onCreatePlaylist: () -> Unit = {},
) {
    val shownRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    if (shownRoute == Routes.Player.route || shownRoute == Routes.Queue.route) return
    val mode = AppModePref.mode
    val tabs = rememberTabNavigation(navController)
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .width(88.dp)
            .background(AppShade)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 24.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        navSlotsForMode(mode).filter { it != NavSlotKind.ORB }.forEach { slot ->
            val tabSpec = slot.toTabSpec(mode)
            Row(Modifier.fillMaxWidth().height(72.dp)) {
                NavBarTab(
                    iconRes = tabSpec.iconRes,
                    label = stringResource(tabSpec.labelRes),
                    selected = tabSpec.route != null && tabs.selected == tabSpec.route,
                    selectedVector = tabSpec.selectedVector,
                    unselectedVector = tabSpec.unselectedVector,
                    onClick = {
                        if (slot == NavSlotKind.CREATE) onCreatePlaylist()
                        else tabSpec.destination?.let { tabs.open(it) }
                    },
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        CenterModeOrb(
            mode = mode,
            switcherOpen = switcherOpen,
            onToggle = onToggleSwitcher,
        )
    }
}

private val NavBarHeight = 68.dp
private val NavIconSize = 22.dp

@Composable
private fun RowScope.NavBarTab(
    iconRes: Int,
    label: String,
    selected: Boolean,
    selectedVector: ImageVector? = null,
    unselectedVector: ImageVector? = null,
    onClick: () -> Unit,
) {
    val mode = AppModePref.mode
    val inactiveColor = if (mode == AppMode.HUB) OrpheusColors.TextMuted else AppMuted
    val iconTint = if (selected) AppAccent else inactiveColor
    val textColor = if (selected) AppText else inactiveColor
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .heightIn(min = 48.dp)
            .clipToBounds()
            .semantics(mergeDescendants = true) { this.selected = selected }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Tab,
                onClickLabel = label,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 2.dp),
        ) {
            val vectorIcon = if (selected) selectedVector else unselectedVector
            if (vectorIcon != null) {
                Icon(
                    imageVector = vectorIcon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(NavIconSize),
                )
            } else {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(NavIconSize),
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = label,
                color = textColor,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                letterSpacing = 0.1.sp,
                maxLines = 1,
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(
                    minFontSize = 8.sp,
                    maxFontSize = 10.sp,
                    stepSize = 0.5.sp,
                ),
            )
        }
    }
}
