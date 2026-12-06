package com.music.spotui.ui.navigation

import com.music.spotui.data.preferences.AppMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppModeNavigationTest {

    @Test
    fun everyModeHasFiveSlotsWithCenterOrbAtIndexTwo() {
        for (mode in AppMode.entries) {
            val slots = navSlotsForMode(mode)
            assertEquals("Mode $mode must have 5 slots", 5, slots.size)
            assertEquals("Mode $mode must keep ORB strictly centered at index 2", NavSlotKind.ORB, slots[2])
            assertEquals("Mode $mode must not duplicate ORB", 1, slots.count { it == NavSlotKind.ORB })
        }
    }

    @Test
    fun hubSpotifyAndYtmUseNativeFiveSlotTabs() {
        assertEquals(
            listOf(NavSlotKind.HOME, NavSlotKind.EXPLORE, NavSlotKind.ORB, NavSlotKind.SEARCH, NavSlotKind.LIBRARY),
            navSlotsForMode(AppMode.HUB),
        )
        assertEquals(
            listOf(NavSlotKind.HOME, NavSlotKind.SEARCH, NavSlotKind.ORB, NavSlotKind.LIBRARY, NavSlotKind.CREATE),
            navSlotsForMode(AppMode.SPOTIFY),
        )
        assertFalse(NavSlotKind.EXPLORE in navSlotsForMode(AppMode.SPOTIFY))

        assertEquals(
            listOf(NavSlotKind.HOME, NavSlotKind.EXPLORE, NavSlotKind.ORB, NavSlotKind.SAMPLES, NavSlotKind.LIBRARY),
            navSlotsForMode(AppMode.YTM),
        )
        assertFalse(NavSlotKind.SEARCH in navSlotsForMode(AppMode.YTM))
    }

    @Test
    fun modeSwitcherExpandsOnlyTheActiveModeWithLabel() {
        for (active in AppMode.entries) {
            val pills = modeSwitcherPillStates(active)
            assertEquals(listOf(AppMode.HUB, AppMode.YTM, AppMode.SPOTIFY), pills.map { it.mode })
            assertEquals(1, pills.count { it.expanded })
            assertEquals(1, pills.count { it.showLabel })
            val expanded = pills.single { it.expanded }
            assertEquals(active, expanded.mode)
            assertTrue(expanded.showLabel)
            pills.filter { it.mode != active }.forEach { inactive ->
                assertFalse(inactive.expanded)
                assertFalse(inactive.showLabel)
            }
        }
    }

    @Test
    fun switchingModesFallsBackToHomeWhenCurrentTabIsUnavailable() {
        assertTrue(shouldFallbackToHomeOnModeChange(Routes.Samples.route, AppMode.SPOTIFY))
        assertEquals(Routes.Home.route, resolveRouteAfterModeChange(Routes.Samples.route, AppMode.SPOTIFY))

        assertTrue(shouldFallbackToHomeOnModeChange(Routes.Samples.route, AppMode.HUB))
        assertEquals(Routes.Home.route, resolveRouteAfterModeChange(Routes.Samples.route, AppMode.HUB))

        assertFalse(shouldFallbackToHomeOnModeChange(Routes.Samples.route, AppMode.YTM))
        assertEquals(Routes.Samples.route, resolveRouteAfterModeChange(Routes.Samples.route, AppMode.YTM))

        assertTrue(shouldFallbackToHomeOnModeChange(Routes.Explore.route, AppMode.SPOTIFY))
        assertEquals(Routes.Home.route, resolveRouteAfterModeChange(Routes.Explore.route, AppMode.SPOTIFY))
        assertFalse(shouldFallbackToHomeOnModeChange(Routes.Explore.route, AppMode.YTM))

        assertTrue(shouldFallbackToHomeOnModeChange(Routes.Search.route, AppMode.YTM))
        assertEquals(Routes.Home.route, resolveRouteAfterModeChange(Routes.Search.route, AppMode.YTM))
        assertFalse(shouldFallbackToHomeOnModeChange(Routes.Search.route, AppMode.SPOTIFY))

        for (target in AppMode.entries) {
            assertFalse(shouldFallbackToHomeOnModeChange(Routes.Home.route, target))
            assertFalse(shouldFallbackToHomeOnModeChange(Routes.Library.route, target))
            assertFalse(shouldFallbackToHomeOnModeChange(Routes.Settings.route, target))
            assertFalse(shouldFallbackToHomeOnModeChange("playlist/abc", target))
            assertFalse(shouldFallbackToHomeOnModeChange(null, target))
        }
    }
}
