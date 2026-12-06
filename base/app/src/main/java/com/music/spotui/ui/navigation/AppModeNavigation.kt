package com.music.spotui.ui.navigation

import com.music.spotui.data.preferences.AppMode

/**
 * Logical slot kinds in the 5-slot bottom navigation bar.
 * [ORB] always occupies index 2 (strictly centered).
 */
enum class NavSlotKind {
    HOME,
    EXPLORE,
    ORB,
    SEARCH,
    LIBRARY,
    SAMPLES,
    CREATE,
}

/**
 * State of a single pill inside the floating mode switcher capsule.
 * Only the active mode is expanded with a label; the two inactive modes collapse to icon circles.
 */
data class ModeSwitcherPillState(
    val mode: AppMode,
    val expanded: Boolean,
    val showLabel: Boolean,
)

/**
 * Native 5-slot bottom bar layout for each [AppMode]:
 * - [AppMode.HUB]: Home · Explore · [Orpheus] · Search · Library
 * - [AppMode.SPOTIFY]: Home · Search · [Orpheus] · Library · Create (+)
 * - [AppMode.YTM]: Home · Explore · [Orpheus] · Samples · Library (search lives in YTM header)
 */
fun navSlotsForMode(mode: AppMode): List<NavSlotKind> = when (mode) {
    AppMode.HUB -> listOf(
        NavSlotKind.HOME,
        NavSlotKind.EXPLORE,
        NavSlotKind.ORB,
        NavSlotKind.SEARCH,
        NavSlotKind.LIBRARY,
    )
    AppMode.SPOTIFY -> listOf(
        NavSlotKind.HOME,
        NavSlotKind.SEARCH,
        NavSlotKind.ORB,
        NavSlotKind.LIBRARY,
        NavSlotKind.CREATE,
    )
    AppMode.YTM -> listOf(
        NavSlotKind.HOME,
        NavSlotKind.EXPLORE,
        NavSlotKind.ORB,
        NavSlotKind.SAMPLES,
        NavSlotKind.LIBRARY,
    )
}

/** All screen routes that belong to bottom-bar tabs across any mode. */
val AllBottomTabRoutes: Set<String> = setOf(
    Routes.Home.route,
    Routes.Explore.route,
    Routes.Search.route,
    Routes.Samples.route,
    Routes.Library.route,
)

/** Screen routes reachable from bottom-bar tabs in [mode] (excludes action slots like [NavSlotKind.CREATE]). */
fun tabRoutesForMode(mode: AppMode): Set<String> =
    navSlotsForMode(mode).mapNotNullTo(LinkedHashSet()) { it.screenRouteOrNull() }

internal fun NavSlotKind.screenRouteOrNull(): String? = when (this) {
    NavSlotKind.HOME -> Routes.Home.route
    NavSlotKind.EXPLORE -> Routes.Explore.route
    NavSlotKind.SEARCH -> Routes.Search.route
    NavSlotKind.SAMPLES -> Routes.Samples.route
    NavSlotKind.LIBRARY -> Routes.Library.route
    NavSlotKind.ORB, NavSlotKind.CREATE -> null
}

/**
 * True when [currentRoute] is a mode-specific bottom-bar tab that does not exist in [targetMode],
 * so switching modes should safely fall back to [Routes.Home.route].
 */
fun shouldFallbackToHomeOnModeChange(currentRoute: String?, targetMode: AppMode): Boolean {
    if (currentRoute.isNullOrBlank()) return false
    return currentRoute in AllBottomTabRoutes && currentRoute !in tabRoutesForMode(targetMode)
}

/**
 * Resolves the safe route after switching to [targetMode]: returns [Routes.Home.route] if
 * [currentRoute] is an unavailable tab in [targetMode], otherwise preserves [currentRoute].
 */
fun resolveRouteAfterModeChange(currentRoute: String?, targetMode: AppMode): String? =
    if (shouldFallbackToHomeOnModeChange(currentRoute, targetMode)) Routes.Home.route
    else currentRoute

/**
 * Computes pill expansion states for the floating mode switcher capsule.
 * Invariant: exactly one mode (equal to [activeMode]) is expanded and displays its label.
 */
fun modeSwitcherPillStates(activeMode: AppMode): List<ModeSwitcherPillState> =
    listOf(AppMode.HUB, AppMode.YTM, AppMode.SPOTIFY).map { mode ->
        val active = mode == activeMode
        ModeSwitcherPillState(mode = mode, expanded = active, showLabel = active)
    }
