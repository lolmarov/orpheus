package com.music.spotui.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R

/**
 * UI typeface: Manrope (SIL Open Font License 1.1), a free geometric sans close to the official
 * app's look. Each weight (400..800) is bundled as an independent static TTF without an `fvar`
 * table so OEM Android renderers (RealmeUI / ColorOS / Xiaomi) never fall back to ExtraLight 200.
 * All five static cuts cover Latin, Cyrillic, and Greek glyphs.
 */
internal val ownSans = FontFamily(
    Font(R.font.app_sans_regular, FontWeight.Normal),
    Font(R.font.app_sans_medium, FontWeight.Medium),
    Font(R.font.app_sans_semibold, FontWeight.SemiBold),
    Font(R.font.app_sans_bold, FontWeight.Bold),
    Font(R.font.app_sans_extrabold, FontWeight.ExtraBold),
)

/** The app's font: Manrope, or the phone's system font when chosen in the settings (AppFontPref). */
val AppSans: FontFamily get() = if (com.music.spotui.data.preferences.AppFontPref.system) FontFamily.Default else ownSans

// Kept as an alias so existing references (Theme.kt etc.) don't break.
val Montserrat: FontFamily get() = AppSans

private fun typography(family: FontFamily): Typography {
    val base = TextStyle(fontFamily = family)
    val title = TextStyle(fontFamily = family, fontWeight = FontWeight.Bold)
    return Typography(
        displayLarge = title, displayMedium = title, displaySmall = title,
        headlineLarge = title, headlineMedium = title, headlineSmall = title,
        titleLarge = base.copy(fontWeight = FontWeight.Bold),
        titleMedium = base.copy(fontWeight = FontWeight.Bold),
        titleSmall = base.copy(fontWeight = FontWeight.Bold),
        bodyLarge = base.copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodyMedium = base, bodySmall = base,
        labelLarge = base, labelMedium = base, labelSmall = base,
    )
}

internal val ownTypography by lazy { typography(ownSans) }
private val systemTypography by lazy { typography(FontFamily.Default) }

val Typography: Typography get() = if (com.music.spotui.data.preferences.AppFontPref.system) systemTypography else ownTypography
