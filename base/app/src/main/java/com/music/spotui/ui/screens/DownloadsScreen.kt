package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import com.music.spotui.data.local.HubLibraryNavigation
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppBackground

/**
 * Legacy Downloads route target kept only to redirect old deep links / shortcuts cleanly
 * into Library with the `Скачанное` filter enabled (PLAN.MD §1.2).
 */
@Deprecated("Standalone DownloadsScreen was removed; use Library with Скачанное filter.")
@Composable
fun DownloadsScreen(navController: NavController) {
    LaunchedEffect(Unit) {
        HubLibraryNavigation.requestDownloadedFilter()
        navController.navigate(Routes.Library.route) {
            popUpTo(Routes.Downloads.route) { inclusive = true }
            launchSingleTop = true
        }
    }
    Box(Modifier.fillMaxSize().background(AppBackground))
}
