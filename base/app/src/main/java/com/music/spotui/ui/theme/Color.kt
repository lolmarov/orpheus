package com.music.spotui.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref

/**
 * Matte nocturnal color tokens for Orpheus Hub mode (derived from DESIGN.md & assets/orpheus-logo.svg).
 * Brand gradient (#FF9052 -> #FF4569 -> #CA24A5) is strictly restricted to [OrpheusLyreMark].
 */
object OrpheusColors {
    val Background = Color(0xFF0A0C12)
    val Surface = Color(0xFF131620)
    val SurfaceElevated = Color(0xFF161A26)
    val SurfaceRaised = Color(0xFF1B1F2E)
    val SurfaceMuted = Color(0xFF242B3E)
    val HairlineBorder = Color(0xFF22293D)
    val Divider = Color(0xFF1D2233)
    val TextPrimary = Color(0xFFF2F4F8)
    val TextSecondary = Color(0xFF8C95AA)
    val TextMuted = Color(0xFF5A6378)
    val AccentCoral = Color(0xFFE6536D)

    val SpotifyBrand = Color(0xFF1DB954)
    val YouTubeMusicBrand = Color(0xFFE5394F)

    val YtmBackground = Color(0xFF030303)
    val YtmSurface = Color(0xFF181818)
    val YtmSurfaceRaised = Color(0xFF212121)
    val YtmAccent = Color(0xFFFF0033)

    val OrbBackground = Color(0xFF171B28)
    val OrbBorder = Color(0xFF2A324A)
    val SwitcherBorder = Color(0xFF2B334B)
    val SwitcherInactive = Color(0xFF131724)
    val SwitcherActive = Color(0xFF29314A)
}

/** The page: black with the AMOLED setting (an extension's look never undoes it), else the active mode's background. */
val AppBackground: Color get() = when {
    app.myspoti.power.EnergySettings.oledBlack -> Color.Black
    else -> when (AppModePref.mode) {
        AppMode.HUB -> com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.BACKGROUND) ?: OrpheusColors.Background
        AppMode.YTM -> OrpheusColors.YtmBackground
        AppMode.SPOTIFY -> com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.BACKGROUND) ?: Color(0xFF121212)
    }
}

val GridBackground: Color get() = when (AppModePref.mode) {
    AppMode.HUB -> com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.SURFACE) ?: OrpheusColors.Surface
    AppMode.YTM -> OrpheusColors.YtmSurface
    AppMode.SPOTIFY -> com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.SURFACE) ?: tone(0xFF2A2A2A)
}

/** The accent (Orpheus coral in Hub, YT Music red in YTM, Spotify accent in Spotify). */
val AppPalette: Color get() = AppAccent
val AppAccent: Color get() = when (AppModePref.mode) {
    AppMode.HUB -> com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.ACCENT)
        ?: com.music.spotui.data.preferences.DynamicColorPref.accent()
        ?: OrpheusColors.AccentCoral
    AppMode.YTM -> OrpheusColors.YtmAccent
    AppMode.SPOTIFY -> com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.ACCENT)
        ?: com.music.spotui.data.preferences.DynamicColorPref.accent()
        ?: com.music.spotui.data.api.SupportReminder.accentColor
}

/** Primary text and icons. */
val AppText: Color get() = when (AppModePref.mode) {
    AppMode.HUB -> OrpheusColors.TextPrimary
    AppMode.YTM, AppMode.SPOTIFY -> Color.White
}

/** Secondary text and icons. */
val AppMuted: Color get() = when (AppModePref.mode) {
    AppMode.HUB -> OrpheusColors.TextSecondary
    AppMode.YTM -> Color(0xFFAAAAAA)
    AppMode.SPOTIFY -> Color(0xFFB3B3B3)
}

/** Destructive actions (delete, leave, block) and failures shown as text. */
val AppDestructive = Color(0xFFF15E6C)

/** What a tint is mixed with to make a header or bottom dock shade. */
val AppShade: Color get() = when {
    app.myspoti.power.EnergySettings.oledBlack -> Color.Black
    else -> when (AppModePref.mode) {
        AppMode.HUB -> OrpheusColors.Background
        AppMode.YTM -> OrpheusColors.YtmBackground
        AppMode.SPOTIFY -> Color.Black
    }
}

/** One of the palette's raised greys (#181818 ... #3E3E3E): "a bit raised from the page". */
fun tone(argb: Long): Color = Color(argb)

/** The cover's colour as a page header: darkened toward black, so the title stays readable. */
fun headerTint(tint: Color, amount: Float): Color = lerp(tint, Color.Black, amount)
