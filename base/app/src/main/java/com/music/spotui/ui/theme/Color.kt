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
    val Background = Color(0xFF0A090E)
    val Surface = Color(0xFF15131C)
    val SurfaceElevated = Color(0xFF1A1723)
    val SurfaceRaised = Color(0xFF221E2D)
    val SurfaceMuted = Color(0xFF2B2638)
    val HairlineBorder = Color(0xFF282334)
    val Divider = Color(0xFF1E1A28)
    val TextPrimary = Color(0xFFF7F8FC)
    val TextSecondary = Color(0xFFA09AB0)
    val TextMuted = Color(0xFF6E687F)
    val AccentCoral = Color(0xFFFF4F6D)

    val SpotifyBrand = Color(0xFF1ED760)
    val YouTubeMusicBrand = Color(0xFFFF3D5A)

    val YtmBackground = Color(0xFF030303)
    val YtmSurface = Color(0xFF181818)
    val YtmSurfaceRaised = Color(0xFF212121)
    val YtmAccent = Color(0xFFFF0033)

    val OrbBackground = Color(0xFF171420)
    val OrbBorder = Color(0xFF322B42)
    val SwitcherBorder = Color(0xFF312A42)
    val SwitcherInactive = Color(0xFF15131C)
    val SwitcherActive = Color(0xFF2C253B)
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
