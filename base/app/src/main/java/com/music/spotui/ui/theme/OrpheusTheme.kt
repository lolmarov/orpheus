package com.music.spotui.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Orpheus Hub §6 material tokens (PLAN.MD §6, home.png, mix.png, genres.png, demo.html).
 * Kept cleanly additive alongside [OrpheusColors] so existing tests and native Spotify/YTM
 * palettes remain untouched.
 */
object OrpheusHubColors {
    val Background = Color(0xFF0A090E)
    val Surface = Color(0xFF14121B)
    val SurfaceRaised = Color(0xFF211E28)
    val Coral = Color(0xFFFF657E)
    val Peach = Color(0xFFFF9B79)

    val TextPrimary = Color(0xFFFAF8FF)
    val TextSecondary = Color(0xFFB6B0C1)
    val TextMuted = Color(0xFF8C859B)
    val Separator = Color(0xFF302B39)

    /** Subtle top highlight (<= 14% white) strictly reserved for approved hero/mix surfaces. */
    val HeroTopHighlight = Color(0x1EFFFFFF)

    val SpotifyLikedBg = Color(0xFF101D18)
    val SpotifyLikedAccent = Color(0xFF4CDE8E)
    val YtmLikedBg = Color(0xFF23151B)
    val YtmLikedAccent = Color(0xFFFF6487)

    val AiDjDoorBg = Color(0xFF1C1724)
    val AiDjDoorGlow = Color(0xFF67233B)
    val AiDjDoorSubtitle = Color(0xFFDFCFD8)

    val MixPlayTriangle = Color(0xFFF7EEF2)
    val MixSubtitle = Color(0xFFC9C1CF)
    val StatsBarCoral = Color(0xFFFF728E)
    val SearchFieldBg = Color(0xFF1A1820)

    val FilterChipActiveBg = Color(0xFFFBE2E8)
    val FilterChipActiveFg = Color(0xFF300D18)
    val FilterChipInactiveBg = Color(0xFF1C1924)
}

object OrpheusHubRadii {
    val CoverSmall: Dp = 8.dp
    val Cover: Dp = 10.dp
    val Action: Dp = 12.dp
    val ActionLarge: Dp = 14.dp
    val GenreTile: Dp = 13.dp
    val FilterPillShape = RoundedCornerShape(50)
}

object OrpheusHubSpacing {
    val HorizontalPadding: Dp = 20.dp
    val CompactHorizontalPadding: Dp = 16.dp
    val MinTouchTarget: Dp = 48.dp
    val GenreGridGap: Dp = 10.dp
}

/**
 * Hub typographic scale preserving [AppSans] (Manrope / system font pref) with tabular numerals
 * (`tnum`) on numeric counts, stats, timers, and chart ranks so numbers stay horizontally stable.
 */
object OrpheusHubTypography {
    val SectionTitle: TextStyle
        get() = TextStyle(
            fontFamily = AppSans,
            fontSize = 17.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.3).sp,
        )

    val RowTitle: TextStyle
        get() = TextStyle(
            fontFamily = AppSans,
            fontSize = 14.5.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.2).sp,
        )

    val Metadata: TextStyle
        get() = TextStyle(
            fontFamily = AppSans,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
        )

    val TabularStat: TextStyle
        get() = TextStyle(
            fontFamily = AppSans,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            fontFeatureSettings = "tnum",
        )

    val TabularMeta: TextStyle
        get() = TextStyle(
            fontFamily = AppSans,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = "tnum",
        )
}

@Immutable
data class OrpheusHubTokens(
    val background: Color = OrpheusHubColors.Background,
    val surface: Color = OrpheusHubColors.Surface,
    val surfaceRaised: Color = OrpheusHubColors.SurfaceRaised,
    val coral: Color = OrpheusHubColors.Coral,
    val peach: Color = OrpheusHubColors.Peach,
    val textPrimary: Color = OrpheusHubColors.TextPrimary,
    val textSecondary: Color = OrpheusHubColors.TextSecondary,
    val textMuted: Color = OrpheusHubColors.TextMuted,
    val separator: Color = OrpheusHubColors.Separator,
    val coverRadius: Dp = OrpheusHubRadii.Cover,
    val actionRadius: Dp = OrpheusHubRadii.Action,
    val horizontalPadding: Dp = OrpheusHubSpacing.HorizontalPadding,
    val minTouchTarget: Dp = OrpheusHubSpacing.MinTouchTarget,
)

val LocalOrpheusHubTokens = staticCompositionLocalOf { OrpheusHubTokens() }

object OrpheusTheme {
    val tokens: OrpheusHubTokens
        @Composable get() = LocalOrpheusHubTokens.current
}

@Composable
fun OrpheusHubTheme(
    tokens: OrpheusHubTokens = OrpheusHubTokens(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalOrpheusHubTokens provides tokens, content = content)
}
