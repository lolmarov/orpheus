package com.music.spotui.ui.theme

import android.app.Activity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref

/** Matte nocturnal Orpheus palette for Hub mode. */
private fun orpheusColorScheme(accent: Color) = darkColorScheme(
    primary = accent,
    onPrimary = OrpheusColors.TextPrimary,
    primaryContainer = accent,
    onPrimaryContainer = OrpheusColors.TextPrimary,
    secondary = OrpheusColors.TextPrimary,
    onSecondary = OrpheusColors.Background,
    secondaryContainer = OrpheusColors.SurfaceMuted,
    onSecondaryContainer = OrpheusColors.TextPrimary,
    tertiary = accent,
    onTertiary = OrpheusColors.TextPrimary,
    background = AppBackground,
    onBackground = OrpheusColors.TextPrimary,
    surface = OrpheusColors.Surface,
    onSurface = OrpheusColors.TextPrimary,
    surfaceVariant = OrpheusColors.SurfaceRaised,
    onSurfaceVariant = OrpheusColors.TextSecondary,
    surfaceTint = Color.Transparent,
    surfaceDim = AppBackground,
    surfaceBright = OrpheusColors.SurfaceRaised,
    surfaceContainerLowest = AppBackground,
    surfaceContainerLow = OrpheusColors.Surface,
    surfaceContainer = OrpheusColors.SurfaceElevated,
    surfaceContainerHigh = OrpheusColors.SurfaceRaised,
    surfaceContainerHighest = OrpheusColors.SurfaceMuted,
    inverseSurface = OrpheusColors.TextPrimary,
    inverseOnSurface = OrpheusColors.Background,
    inversePrimary = accent,
    outline = OrpheusColors.HairlineBorder,
    outlineVariant = OrpheusColors.Divider,
    error = AppDestructive,
    onError = Color.Black,
    scrim = Color.Black,
)

/**
 * Spotify's dark palette, so the Material components that read the scheme (switches,
 * sliders, dialogs, spinners, text fields, menus) look like the official app: accent
 * green on black, #121212 background, #1F1F1F/#282828 raised surfaces, #B3B3B3
 * secondary text, and no tonal tint on elevated surfaces.
 */
private fun spotifyColorScheme(accent: Color) = darkColorScheme(
    primary = accent,
    onPrimary = Color.Black,
    primaryContainer = accent,
    onPrimaryContainer = Color.Black,
    secondary = Color.White,
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF2A2A2A),
    onSecondaryContainer = Color.White,
    tertiary = accent,
    onTertiary = Color.Black,
    background = AppBackground,
    onBackground = Color.White,
    surface = AppBackground,
    onSurface = Color.White,
    surfaceVariant = Color(0xFF2A2A2A),
    onSurfaceVariant = Color(0xFFB3B3B3),
    surfaceTint = Color.Transparent,
    surfaceDim = AppBackground,
    surfaceBright = Color(0xFF2A2A2A),
    surfaceContainerLowest = AppBackground,
    surfaceContainerLow = Color(0xFF181818),
    surfaceContainer = Color(0xFF1F1F1F),
    surfaceContainerHigh = Color(0xFF282828),
    surfaceContainerHighest = Color(0xFF3E3E3E),
    inverseSurface = Color.White,
    inverseOnSurface = Color.Black,
    inversePrimary = accent,
    outline = Color(0xFF727272),
    outlineVariant = Color(0xFF3E3E3E),
    error = Color(0xFFF3727F),
    onError = Color.Black,
    scrim = Color.Black,
)

/** YouTube Music's pure dark #030303 palette. */
private fun ytmColorScheme(accent: Color) = darkColorScheme(
    primary = accent,
    onPrimary = Color.White,
    primaryContainer = accent,
    onPrimaryContainer = Color.White,
    secondary = Color.White,
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF282828),
    onSecondaryContainer = Color.White,
    tertiary = accent,
    onTertiary = Color.White,
    background = AppBackground,
    onBackground = Color.White,
    surface = OrpheusColors.YtmSurface,
    onSurface = Color.White,
    surfaceVariant = OrpheusColors.YtmSurfaceRaised,
    onSurfaceVariant = Color(0xFFAAAAAA),
    surfaceTint = Color.Transparent,
    surfaceDim = AppBackground,
    surfaceBright = OrpheusColors.YtmSurfaceRaised,
    surfaceContainerLowest = AppBackground,
    surfaceContainerLow = OrpheusColors.YtmSurface,
    surfaceContainer = OrpheusColors.YtmSurface,
    surfaceContainerHigh = OrpheusColors.YtmSurfaceRaised,
    surfaceContainerHighest = Color(0xFF2E2E2E),
    inverseSurface = Color.White,
    inverseOnSurface = Color.Black,
    inversePrimary = accent,
    outline = Color(0xFF383838),
    outlineVariant = Color(0xFF242424),
    error = AppDestructive,
    onError = Color.Black,
    scrim = Color.Black,
)

@Composable
fun SpotuiTheme(
    content: @Composable () -> Unit
) {
    val energy by app.myspoti.power.EnergySettings.state.collectAsStateWithLifecycle()
    val policy = energy.policy
    androidx.compose.runtime.LaunchedEffect(policy.videoMaxHeight, policy.allowBackgroundLookups) {
        com.music.spotui.video.MusicVideoController.onEnergyPolicyChanged()
    }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    androidx.compose.runtime.remember(configuration) { com.music.spotui.data.preferences.DynamicColorPref.refresh(); true }
    val mode = AppModePref.mode
    val visualScheme: ColorScheme = when (mode) {
        AppMode.HUB -> orpheusColorScheme(AppAccent)
        AppMode.YTM -> ytmColorScheme(AppAccent)
        AppMode.SPOTIFY -> spotifyColorScheme(AppAccent)
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        val bgArgb = AppBackground.toArgb()
        SideEffect {
            val window = (view.context as Activity).window
            val targetRefresh = if (policy.displayRefreshCap > 0f) {
                policy.displayRefreshCap
            } else {
                com.music.spotui.data.preferences.DisplayRefreshRatePref.hz
            }
            window.attributes = window.attributes.apply { preferredRefreshRate = targetRefresh }
            window.statusBarColor = Color.Transparent.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
            window.navigationBarColor = Color.Transparent.toArgb()
            window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = false
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(bgArgb))
        }
    }

    MaterialTheme(
        colorScheme = visualScheme,
        typography = Typography,
    ) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val scale = com.music.spotui.extensions.ExtensionLook.textScale
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides
                if (scale == 1f) density else androidx.compose.ui.unit.Density(density.density, density.fontScale * scale),
        ) {
            androidx.compose.material3.ProvideTextStyle(
                value = androidx.compose.material3.LocalTextStyle.current.copy(
                    fontFamily = Montserrat,
                    letterSpacing = (-0.2).sp,
                ),
                content = content,
            )
        }
    }
}
